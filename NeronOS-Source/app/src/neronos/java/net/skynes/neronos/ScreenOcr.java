package net.skynes.neronos;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;

import com.googlecode.tesseract.android.TessBaseAPI;

import net.skynes.neronos.vision.VisionProvider;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public final class ScreenOcr {
    private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor();

    public static void releaseModel() {
        WORKER.execute(PaddleReader::release);
    }
    private static final int LINE = TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE;
    private static final int WORD = TessBaseAPI.PageIteratorLevel.RIL_WORD;
    private static final List<String> LANGUAGES = List.of("eng", "rus", "chi_sim", "chi_tra", "jpn");
    record Word(int start, int end, Rect bounds) {}

    public record Line(String text, int centerX, int centerY) {}

    public record Reading(List<Line> lines, Rect area, int confidence, boolean needsVision, String preview, String engine) {}

    public static final class History {
        record Row(String text, float score) {}
        Map<String, Row> rows = Map.of();
        int reused;
        public int reusedLines() { return reused; }
    }

    static boolean uncertain(int confidence, List<Line> lines) {
        return confidence < 75 || lines.stream().mapToLong(line -> line.text().codePoints().filter(Character::isLetterOrDigit).count()).sum() < 8;
    }

    public static Reading readAndRecycleWindow(Context context, Bitmap image, boolean photo, boolean detect, boolean share)
            throws InterruptedException, ExecutionException, TimeoutException {
        return readAndRecycleWindow(context, image, photo, detect, share, new History());
    }

    public static Reading readAndRecycleWindow(Context context, Bitmap image, boolean photo, boolean detect, boolean share,
                                               History history) throws InterruptedException, ExecutionException, TimeoutException {
        var app = context.getApplicationContext();
        var pending = new AtomicReference<>(image);
        Future<Reading> work = WORKER.submit(() -> {
            var owned = pending.getAndSet(null);
            if (owned == null) throw new InterruptedException();
            var result = new ArrayList<Line>();
            Bitmap crop = null, prepared = null;
            try {
                var area = detect ? PhotoOcr.paper(owned) : new Rect(0, 0, owned.getWidth(), owned.getHeight());
                crop = Bitmap.createBitmap(owned, area.left, area.top, area.width(), area.height());
                if (photo) {
                    var reading = PaddleReader.read(app, crop, area, share, WORKER, history);
                    if (reading != null) return reading;
                }
                history.rows = Map.of();
                history.reused = 0;
                prepared = photo ? PhotoOcr.enhance(crop) : crop;
                float scaleX = (float) area.width() / prepared.getWidth();
                float scaleY = (float) area.height() / prepared.getHeight();
                int confidence = recognize(app, prepared, List.of(), lines -> {
                    int length = 0;
                    for (var line : lines) {
                        length += line.text().length() + 1;
                        if (length > 4000 || result.size() == 200) break;
                        result.add(new Line(line.text(), area.left + (int) ((line.left() + line.right()) * scaleX / 2),
                                area.top + (int) ((line.top() + line.bottom()) * scaleY / 2)));
                    }
                }, new int[]{0});
                boolean needsVision = uncertain(confidence, result);
                return new Reading(result, area, confidence, needsVision, share && needsVision ? PhotoOcr.preview(crop) : null, "tesseract");
            } finally {
                if (prepared != null && prepared != crop) prepared.recycle();
                if (crop != null && crop != owned) crop.recycle();
                owned.recycle();
            }
        });
        try {
            return work.get(8, TimeUnit.SECONDS);
        } finally {
            work.cancel(true);
            var unused = pending.getAndSet(null);
            if (unused != null) unused.recycle();
        }
    }

    static Future<?> start(Context context, VisionProvider.Frame frame, Consumer<List<ScreenTranslation.Block>> receive) {
        var app = context.getApplicationContext();
        return WORKER.submit(() -> {
            byte[] bytes = frame.jpeg().clone();
            try {
                var image = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                if (image == null) return;
                try {
                    recognize(app, image, frame.regions(), lines -> app.getMainExecutor().execute(() -> receive.accept(lines)),
                            new int[]{0, 90, -90});
                } finally { image.recycle(); }
            } catch (IOException | RuntimeException | LinkageError unavailable) {
                if (!Thread.currentThread().isInterrupted()) app.getMainExecutor().execute(() -> receive.accept(List.of()));
            } finally { Arrays.fill(bytes, (byte) 0); }
        });
    }

    static File models(Context app) throws IOException {
        var root = new File(app.getNoBackupFilesDir(), "ocr-87416418");
        var directory = new File(root, "tessdata");
        Files.createDirectories(directory.toPath());
        for (String language : LANGUAGES) {
            String name = language + ".traineddata";
            var target = new File(directory, name);
            if (target.isFile()) continue;
            var temp = new File(directory, name + ".part");
            try (var input = app.getAssets().open("tessdata/" + name)) {
                Files.copy(input, temp.toPath(), StandardCopyOption.REPLACE_EXISTING);
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE);
            } finally { temp.delete(); }
        }
        return root;
    }

    private static int recognize(Context app, Bitmap image, List<VisionProvider.Region> regions,
                                  Consumer<List<ScreenTranslation.Block>> receive, int[] angles) throws IOException {
        var root = models(app);
        var engine = new TessBaseAPI();
        try {
            if (!engine.init(root.getAbsolutePath(), String.join("+", LANGUAGES), TessBaseAPI.OEM_LSTM_ONLY))
                throw new IOException("OCR engine unavailable");
            engine.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT);
            int confidence = 0;
            for (int angle : angles) {
                if (Thread.currentThread().isInterrupted()) return 0;
                var matrix = new android.graphics.Matrix();
                matrix.setRotate(-angle);
                var upright = angle == 0 ? image : Bitmap.createBitmap(image, 0, 0, image.getWidth(), image.getHeight(), matrix, false);
                try {
                    var lines = read(engine, upright, angle, regions);
                    if (angle == 0 && !lines.isEmpty()) confidence = engine.meanConfidence();
                    if (!lines.isEmpty() && !Thread.currentThread().isInterrupted()) receive.accept(lines);
                } finally {
                    engine.clear();
                    if (upright != image) upright.recycle();
                }
            }
            return confidence;
        } finally { engine.recycle(); }
    }

    private static List<ScreenTranslation.Block> read(TessBaseAPI engine, Bitmap image, int angle, List<VisionProvider.Region> regions) {
        engine.setImage(image);
        if (engine.getUTF8Text() == null || Thread.currentThread().isInterrupted()) return List.of();
        var iterator = engine.getResultIterator();
        if (iterator == null) return List.of();
        var lines = new ArrayList<ScreenTranslation.Block>();
        var words = new ArrayList<Word>();
        var text = new StringBuilder();
        var bounds = new Rect();
        try {
            iterator.begin();
            do {
                String value = iterator.getUTF8Text(WORD);
                var box = iterator.getBoundingRect(WORD);
                if (value != null && !value.isBlank() && box != null && box.intersect(0, 0, image.getWidth(), image.getHeight())) {
                    appendWord(text, words, value.strip(), box);
                    bounds.union(box);
                }
                if (!iterator.isAtFinalElement(LINE, WORD)) continue;
                if (iterator.confidence(LINE) >= (angle == 0 ? 30 : 70) && (angle == 0 || text.length() >= 3)) {
                    append(lines, bounds, text.toString(), angle == 0 ? regions : List.of(), words, angle, image.getWidth(), image.getHeight());
                }
                words.clear();
                bounds.setEmpty();
                text.setLength(0);
            } while (lines.size() < 160 && !Thread.currentThread().isInterrupted() && iterator.next(WORD));
        } finally { iterator.delete(); }
        return lines;
    }

    static void appendWord(StringBuilder text, List<Word> words, String value, Rect box) {
        if (text.length() > 0 && !unspaced(text.codePointBefore(text.length())) && !unspaced(value.codePointAt(0))) text.append(' ');
        int start = text.length();
        text.append(value);
        words.add(new Word(start, text.length(), box));
    }

    static boolean kana(int codePoint) {
        var script = Character.UnicodeScript.of(codePoint);
        return script == Character.UnicodeScript.HIRAGANA || script == Character.UnicodeScript.KATAKANA || codePoint == 'ー';
    }

    private static boolean unspaced(int codePoint) {
        return kana(codePoint) || Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN
                || "，。！？、：；《》「」（）・『』".indexOf(codePoint) >= 0;
    }

    static void append(List<ScreenTranslation.Block> lines, Rect bounds, String text, List<VisionProvider.Region> regions,
                       List<Word> words, int angle, int width, int height) {
        if (text.codePoints().noneMatch(Character::isLetterOrDigit)) return;
        if (words.size() > 1 && text.codePoints().allMatch(code -> Character.UnicodeScript.of(code) == Character.UnicodeScript.HAN)) {
            words = List.of(new Word(0, text.length(), new Rect(bounds)));
        }
        boolean anchored = false;
        var mapped = new ArrayList<Word>();
        int prefix = 0;
        for (var region : regions) {
            var box = new Rect(region.left(), region.top(), region.right(), region.bottom());
            if (!box.contains(bounds)) continue;
            bounds = box;
            anchored = true;
            for (int index = 0; index < lines.size(); index++) {
                var previous = lines.get(index);
                if (previous.left() == box.left && previous.top() == box.top) {
                    text = previous.text() + "\n" + text;
                    prefix = previous.text().length() + 1;
                    mapped.addAll(previous.words());
                    lines.remove(index);
                    break;
                }
            }
            break;
        }
        if (!anchored && text.length() == 1 && "OoОо".contains(text) && bounds.width() >= bounds.height() * .9f) return;
        for (var word : words) {
            var local = new Rect(word.bounds());
            local.offset(-bounds.left, -bounds.top);
            mapped.add(new Word(prefix + word.start(), prefix + word.end(), local));
        }
        var screen = switch (angle) {
            case 90 -> new Rect(height - bounds.bottom, bounds.left, height - bounds.top, bounds.right);
            case -90 -> new Rect(bounds.top, width - bounds.right, bounds.bottom, width - bounds.left);
            default -> bounds;
        };
        lines.add(new ScreenTranslation.Block(screen.left, screen.top, screen.right, screen.bottom, text, true, angle, List.copyOf(mapped)));
    }
}
