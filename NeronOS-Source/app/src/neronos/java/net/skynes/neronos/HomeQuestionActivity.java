package net.skynes.neronos;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

import com.f2p.neron.R;

public final class HomeQuestionActivity extends DragonChatActivity {
    static final int WORKSHOP = 7621;
    enum Entry { TEXT, OPTIONS, MIC, CALL }

    private static final long RETURN_MS = 15_000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static DragonThread recent;
    private static long expires;
    private static final Runnable FORGET = () -> recent = null;

    private static void clearRecent() {
        MAIN.removeCallbacks(FORGET);
        recent = null;
    }

    static void remember(DragonThread thread, String draft) {
        clearRecent();
        thread.draft = draft;
        recent = thread;
        expires = SystemClock.elapsedRealtime() + RETURN_MS;
        MAIN.postDelayed(FORGET, RETURN_MS);
    }

    static DragonThread takeRecent() {
        var chat = recent;
        clearRecent();
        return chat != null && SystemClock.elapsedRealtime() < expires && !chat.account.changed() ? chat : null;
    }

    static void open(HomeActivity home, Entry entry) {
        if (entry != Entry.TEXT) clearRecent();
        home.startActivityForResult(new Intent(home, HomeQuestionActivity.class)
                .setAction("net.skynes.neronos.CHATS").putExtra("entry", entry.name()), WORKSHOP);
        home.questionVisible(true);
    }

    static void reopen(HomeActivity home, HomeTasks.Task task) {
        if (task.finished || task.thread.account.changed()) return;
        clearRecent();
        home.startActivityForResult(DragonThread.transfer(new Intent(home, HomeQuestionActivity.class)
                .putExtra("homeTask", true), task), WORKSHOP);
        home.questionVisible(true);
    }

    @Override boolean overlay() { return true; }
    @Override boolean assistantSession() { return false; }

    static String preset(String text, boolean playing) {
        String command = text.toLowerCase(java.util.Locale.ROOT).trim()
                .replaceAll("[.,!?…]+", " ").trim().replaceAll("\\s+", " ")
                .replaceFirst("^(нерон|нейрончик|нерончик|нейрон|neron) ", "");
        return switch (command) {
            case "давай поиграем", "поиграем", "во что поиграть", "во что можем поиграть", "во что можно поиграть",
                    "какие есть игры", "let's play", "what can we play", "show games" -> "games";
            case "что можем добавить", "что можно добавить", "что можно добавить на экран", "покажи пресеты",
                    "какие есть сценарии", "what can we add", "show presets" -> "discover";
            case "не публикуй", "не публикуй мои работы", "ничего не публикуй", "отключи автопубликацию",
                    "не публикуй мои сцены", "disable auto-publishing", "don't publish my work" -> "private";
            case "давай поиграем в баскетбол", "давай в баскетбол",
                    "давай сыграем в баскетбол", "поиграем в баскетбол", "сыграем в баскетбол",
                    "play basketball", "let's play basketball" -> playing ? null : "basketball";
            case "хватит", "хватит играть", "закончить игру", "закончи игру", "игра окончена", "верни как было",
                    "заверши сценарий", "stop playing", "stop game", "end game", "stop", "enough" -> playing ? "stop" : null;
            default -> null;
        };
    }

    @Override boolean homeCommand(String text) {
        var book = HomeScenes.read(this);
        String command = preset(text, HomeScenes.temporary(book));
        if (command == null) return false;
        if (command.equals("private")) {
            HomePresets.automatic(this, false);
            android.widget.Toast.makeText(this, R.string.scene_workshop_private, android.widget.Toast.LENGTH_LONG).show();
            return true;
        }
        if (command.equals("discover") || command.equals("games")) {
            setResult(RESULT_OK, new Intent().putExtra("games", command.equals("games")));
            return true;
        }
        String status = HomeScenes.runScenario(this, HomeScenes.active(book), command);
        if (!status.equals("done") || !command.equals("stop")) android.widget.Toast.makeText(this,
                status.equals("done") ? R.string.scene_game_hint : R.string.scene_failed, android.widget.Toast.LENGTH_LONG).show();
        return true;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (isFinishing() || state != null) return;
        var bars = getWindow().getInsetsController();
        if (bars != null) {
            bars.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            bars.hide(WindowInsets.Type.systemBars());
        }
        if (getIntent().getBooleanExtra("homeTask", false)) return;
        String entry = getIntent().getStringExtra("entry");
        if (Entry.MIC.name().equals(entry)) whenFocused(() -> listen(false));
        else if (Entry.CALL.name().equals(entry)) whenFocused(this::action);
        else if (Entry.OPTIONS.name().equals(entry)) whenFocused(this::options);
        else typeQuestion();
    }
}
