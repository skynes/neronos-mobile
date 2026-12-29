package net.skynes.neronos.localai;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Small private bounded chat memory for local fallback; no images or audio are stored. */
public final class LocalConversationMemory {
    private static final String FILE = "local_ai_conversation_memory";
    private static final String TURNS = "turns";

    private final SharedPreferences preferences;
    private final Buffer buffer = new Buffer();

    public LocalConversationMemory(Context context) {
        preferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public synchronized String prompt(String userText) {
        buffer.replace(read());
        return buffer.prompt(userText);
    }

    public synchronized void append(String userText, String assistantText) {
        buffer.replace(read());
        buffer.append(userText, assistantText);
        try {
            JSONArray json = new JSONArray();
            for (Turn turn : buffer.turns()) {
                JSONObject item = new JSONObject();
                item.put("user", turn.user());
                item.put("assistant", turn.assistant());
                json.put(item);
            }
            preferences.edit().putString(TURNS, json.toString()).apply();
        } catch (org.json.JSONException impossible) {
            throw new IllegalStateException("cannot store local conversation memory", impossible);
        }
    }

    public synchronized void clear() {
        buffer.clear();
        preferences.edit().remove(TURNS).apply();
    }

    private List<Turn> read() {
        ArrayList<Turn> result = new ArrayList<>();
        String raw = preferences.getString(TURNS, "");
        if (raw == null || raw.isBlank()) return result;
        try {
            JSONArray json = new JSONArray(raw);
            for (int i = Math.max(0, json.length() - Buffer.MAX_TURNS); i < json.length(); i++) {
                JSONObject item = json.getJSONObject(i);
                String user = item.optString("user", "").trim();
                String assistant = item.optString("assistant", "").trim();
                if (!user.isEmpty() && !assistant.isEmpty()) result.add(new Turn(user, assistant));
            }
        } catch (org.json.JSONException | RuntimeException invalid) {
            clear();
        }
        return result;
    }

    private static String trim(String text, int limit) {
        String value = text == null ? "" : text.trim();
        return value.length() <= limit ? value : value.substring(0, limit);
    }

    private record Turn(String user, String assistant) {}

    /** Pure bounded memory used by the Android wrapper and JVM tests. */
    static final class Buffer {
        static final int MAX_TURNS = 4;
        static final int MAX_CHARS = 6000;
        private final ArrayDeque<Turn> turns = new ArrayDeque<>();

        void replace(List<Turn> source) {
            turns.clear();
            if (source == null) return;
            for (Turn turn : source) {
                if (turn != null && !turn.user().isBlank() && !turn.assistant().isBlank()) {
                    turns.addLast(new Turn(trim(turn.user(), 1200), trim(turn.assistant(), 1800)));
                }
            }
            while (turns.size() > MAX_TURNS) turns.removeFirst();
        }

        void append(String userText, String assistantText) {
            turns.addLast(new Turn(trim(userText, 1200), trim(assistantText, 1800)));
            while (turns.size() > MAX_TURNS) turns.removeFirst();
        }

        String prompt(String userText) {
            String current = trim(userText, 2000);
            if (turns.isEmpty()) return current;
            ArrayDeque<Turn> selected = new ArrayDeque<>(turns);
            while (!selected.isEmpty() && render(selected, current).length() > MAX_CHARS) {
                selected.removeFirst();
            }
            String result = render(selected, current);
            // The current request is always retained; avoid returning a tail cut through its text.
            return result.length() <= MAX_CHARS ? result : current.substring(0, Math.min(current.length(), MAX_CHARS));
        }

        List<Turn> turns() { return List.copyOf(turns); }
        int size() { return turns.size(); }
        void clear() { turns.clear(); }

        private static String render(Iterable<Turn> history, String current) {
            StringBuilder result = new StringBuilder("Recent local conversation:\n");
            for (Turn turn : history) {
                result.append("User: ").append(turn.user()).append('\n')
                        .append("Assistant: ").append(turn.assistant()).append('\n');
            }
            result.append("Current user message: ").append(current);
            return result.toString();
        }
    }
}
