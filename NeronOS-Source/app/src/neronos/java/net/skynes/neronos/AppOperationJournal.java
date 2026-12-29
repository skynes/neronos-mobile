package net.skynes.neronos;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Small persistent, non-secret audit trail for package operations. */
final class AppOperationJournal {
    private static final String PREFS = "app_operations";
    private static final String EVENTS = "events";
    private static final int LIMIT = 20;

    record Event(long time, String operation, String packageName, String outcome, String detail) {
        Event {
            operation = safe(operation);
            packageName = safe(packageName);
            outcome = safe(outcome);
            detail = safe(detail);
        }

        String line() {
            String separator = " \u00B7 ";
            String suffix = detail == null || detail.isBlank() ? "" : separator + detail;
            return operation + separator + packageName + separator + outcome + suffix;
        }
    }

    private AppOperationJournal() {}

    static synchronized void record(Context context, String operation, String packageName,
                                    String outcome, String detail) {
        List<Event> events = new ArrayList<>(read(context));
        events.add(new Event(System.currentTimeMillis(), safe(operation), safe(packageName),
                safe(outcome), safe(detail)));
        if (events.size() > LIMIT) events = events.subList(events.size() - LIMIT, events.size());
        try {
            JSONArray json = new JSONArray();
            for (Event event : events) {
                JSONObject item = new JSONObject();
                item.put("time", event.time());
                item.put("operation", event.operation());
                item.put("package", event.packageName());
                item.put("outcome", event.outcome());
                item.put("detail", event.detail());
                json.put(item);
            }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(EVENTS, json.toString()).apply();
        } catch (JSONException ignored) {
            // Journal failure must never block or change the package operation.
        }
    }

    static synchronized List<Event> read(Context context) {
        String raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(EVENTS, "[]");
        List<Event> result = new ArrayList<>();
        try {
            JSONArray json = new JSONArray(raw);
            for (int i = 0; i < json.length(); i++) {
                JSONObject event = json.optJSONObject(i);
                if (event == null) continue;
                result.add(new Event(event.optLong("time"), safe(event.optString("operation")),
                        safe(event.optString("package")), safe(event.optString("outcome")),
                        safe(event.optString("detail"))));
            }
        } catch (JSONException | RuntimeException ignored) {}
        Collections.reverse(result);
        return result;
    }

    private static String safe(String value) {
        if (value == null) return "";
        return value.replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim();
    }
}
