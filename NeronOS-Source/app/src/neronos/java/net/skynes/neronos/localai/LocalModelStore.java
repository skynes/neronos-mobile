package net.skynes.neronos.localai;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;

/**
 * Private model store. Downloads are explicit, resumable and atomic: a partial
 * GGUF can never become the active model. No model is bundled in the APK.
 */
public final class LocalModelStore {
    public interface Progress {
        void onProgress(long downloadedBytes, long totalBytes);
        default boolean isCancelled() { return false; }
    }

    public static final Progress NONE = new Progress() {
        @Override public void onProgress(long downloadedBytes, long totalBytes) {}
    };

    private final File root;

    public LocalModelStore(Context context) {
        this(new File(context.getNoBackupFilesDir(), "local-models"));
    }

    public LocalModelStore(File root) {
        if (root == null) throw new NullPointerException("root");
        this.root = root;
    }

    public File root() { return root; }

    public File modelFile(LocalModelSpec spec) {
        return new File(new File(root, spec.id()), spec.fileName());
    }

    /** Fast UI check. Full SHA-256 verification happens before native load. */
    public boolean isInstalled(LocalModelSpec spec) {
        File file = modelFile(spec);
        return file.isFile() && file.length() == spec.sizeBytes();
    }

    public void verifyInstalled(LocalModelSpec spec) throws IOException {
        File file = modelFile(spec);
        if (!file.isFile()) throw new IOException("model is not installed: " + spec.id());
        verify(file, spec);
    }

    public File install(LocalModelSpec spec) throws IOException {
        return install(spec, NONE);
    }

    public File install(LocalModelSpec spec, Progress progress) throws IOException {
        if (spec == null) throw new NullPointerException("spec");
        if (progress == null) progress = NONE;
        File destination = modelFile(spec);
        if (destination.isFile()) {
            try {
                verify(destination, spec);
                return destination;
            } catch (IOException invalid) {
                if (!destination.delete()) throw invalid;
            }
        }
        File parent = destination.getParentFile();
        if (!parent.mkdirs() && !parent.isDirectory()) throw new IOException("cannot create model directory");
        File temporary = new File(parent, spec.fileName() + ".part");
        if (temporary.exists() && temporary.length() > spec.sizeBytes() && !temporary.delete()) {
            throw new IOException("cannot replace oversized partial model");
        }
        try {
            download(spec, temporary, progress);
            verify(temporary, spec);
            try {
                Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return destination;
        } catch (RuntimeException | IOException error) {
            // Keep an incomplete download so a transient network loss can resume.
            // A full-size file is never retained after a failed verification.
            if (temporary.length() == spec.sizeBytes()) temporary.delete();
            throw error;
        }
    }

    public boolean delete(LocalModelSpec spec) {
        LocalInferenceEngine.invalidateWeights();
        File file = modelFile(spec);
        File partial = new File(file.getParentFile(), spec.fileName() + ".part");
        boolean removed = (!file.exists() || file.delete()) && (!partial.exists() || partial.delete());
        File parent = file.getParentFile();
        if (removed && parent != null && parent.isDirectory()) parent.delete();
        return removed;
    }

    private static void download(LocalModelSpec spec, File destination, Progress progress) throws IOException {
        if (progress.isCancelled()) throw new DownloadCancelledException();
        long existing = destination.isFile() ? destination.length() : 0;
        if (existing < 0 || existing > spec.sizeBytes()) existing = 0;
        URLConnection raw = URI.create(spec.downloadUrl()).toURL().openConnection();
        if (!(raw instanceof HttpURLConnection connection)) throw new IOException("model URL is not HTTP");
        connection.setInstanceFollowRedirects(true);
        connection.setConnectTimeout(15_000);
        connection.setReadTimeout(90_000);
        connection.setRequestProperty("Accept", "application/octet-stream");
        if (existing > 0) connection.setRequestProperty("Range", "bytes=" + existing + "-");
        try {
            int status = connection.getResponseCode();
            boolean append = existing > 0 && status == HttpURLConnection.HTTP_PARTIAL
                    && contentRangeStartsAt(connection.getHeaderField("Content-Range"), existing);
            if (existing > 0 && !append) existing = 0;
            if (status < 200 || status >= 300) throw new IOException("model download HTTP " + status);
            long bodyLength = connection.getContentLengthLong();
            long total = append && bodyLength > 0 ? existing + bodyLength
                    : bodyLength > 0 ? bodyLength : spec.sizeBytes();
            progress.onProgress(existing, total);
            try (BufferedInputStream input = new BufferedInputStream(connection.getInputStream());
                 FileOutputStream output = new FileOutputStream(destination, append)) {
                byte[] buffer = new byte[1024 * 1024];
                long downloaded = existing;
                int read;
                while ((read = input.read(buffer)) != -1) {
                    if (progress.isCancelled()) throw new DownloadCancelledException();
                    downloaded += read;
                    if (downloaded > spec.sizeBytes()) throw new IOException("model exceeds manifest size");
                    output.write(buffer, 0, read);
                    progress.onProgress(downloaded, total);
                }
            }
        } finally {
            connection.disconnect();
        }
    }

    static boolean contentRangeStartsAt(String header, long offset) {
        if (header == null) return false;
        return header.startsWith("bytes " + offset + "-");
    }

    private static final class DownloadCancelledException extends IOException {
        DownloadCancelledException() { super("model download cancelled"); }
    }

    private static void verify(File file, LocalModelSpec spec) throws IOException {
        if (file.length() != spec.sizeBytes()) {
            throw new IOException("model size mismatch for " + spec.id() + ": " + file.length());
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (BufferedInputStream input = new BufferedInputStream(new FileInputStream(file))) {
                byte[] buffer = new byte[1024 * 1024];
                int read;
                while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
            }
            String actual = hex(digest.digest());
            if (!actual.equals(spec.sha256Lower())) throw new IOException("model SHA-256 mismatch for " + spec.id());
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
        return result.toString();
    }
}
