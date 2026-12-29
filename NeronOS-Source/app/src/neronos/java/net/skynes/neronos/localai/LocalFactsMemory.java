package net.skynes.neronos.localai;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Explicit user-declared facts for local prompts; never inferred or uploaded. */
public final class LocalFactsMemory {
    private static final String FILE = "local_ai_facts_memory";
    private static final String FACTS = "facts";
    private final SharedPreferences preferences;
    private final Buffer buffer = new Buffer();

    public LocalFactsMemory(Context context) {
        preferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public synchronized List<String> facts() {
        buffer.replace(read());
        return buffer.facts();
    }

    public synchronized boolean add(String fact) {
        buffer.replace(read());
        if (!buffer.add(fact)) return false;
        save();
        return true;
    }

    public synchronized void clear() {
        buffer.clear();
        preferences.edit().remove(FACTS).apply();
    }

    public synchronized String augment(String prompt) {
        buffer.replace(read());
        return buffer.augment(prompt);
    }

    private List<String> read() {
        ArrayList<String> result = new ArrayList<>();
        String raw = preferences.getString(FACTS, "");
        if (raw == null || raw.isBlank()) return result;
        try {
            JSONArray json = new JSONArray(raw);
            for (int i = 0; i < json.length(); i++) {
                String fact = json.optString(i, "").trim();
                if (!fact.isEmpty()) result.add(fact);
            }
        } catch (org.json.JSONException | RuntimeException invalid) {
            clear();
        }
        return result;
    }

    private void save() {
        JSONArray json = new JSONArray();
        for (String fact : buffer.facts()) json.put(fact);
        preferences.edit().putString(FACTS, json.toString()).apply();
    }

    /** Pure bounded store used by the Android wrapper and JVM tests. */
    static final class Buffer {
        static final int MAX_FACTS = 16;
        static final int MAX_FACT_CHARS = 240;
        static final int MAX_PROMPT_CHARS = 6000;
        private final ArrayDeque<String> facts = new ArrayDeque<>();

        void replace(List<String> source) {
            facts.clear();
            if (source == null) return;
            for (String fact : source) add(fact);
        }

        boolean add(String raw) {
            String fact = raw == null ? "" : raw.trim();
            if (fact.isEmpty() || fact.length() > MAX_FACT_CHARS) return false;
            if (facts.contains(fact)) return false;
            facts.addLast(fact);
            while (facts.size() > MAX_FACTS) facts.removeFirst();
            return true;
        }

        String augment(String prompt) {
            String current = prompt == null ? "" : prompt.trim();
            if (facts.isEmpty()) return current;
            StringBuilder result = new StringBuilder("User-declared local facts:\n");
            for (String fact : facts) result.append("- ").append(fact).append('\n');
            result.append("\n").append(current);
            if (result.length() <= MAX_PROMPT_CHARS) return result.toString();
            return current.length() <= MAX_PROMPT_CHARS
                    ? current : current.substring(0, MAX_PROMPT_CHARS);
        }

        List<String> facts() { return List.copyOf(facts); }
        int size() { return facts.size(); }
        void clear() { facts.clear(); }
    }
}

