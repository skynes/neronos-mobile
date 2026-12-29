package net.skynes.neronos;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Untrusted provider output is displayed as plain text. No HTML, intents or automatic URL loads. */
record SearchCard(String answer, List<Source> sources, String billing, int inputTokens, int outputTokens,
                  int credits, BigDecimal cost) {
    record Source(String title, String url) {}
    @Override public String toString() { return "SearchCard"; }

    static SearchCard read(ConversationSession.Draft draft, JsonObject data) {
        check(number(data, "version") == 1 && draft.id().equals(text(data, "requestId", 36)));
        String answer = text(data, "answer", 4000);
        List<Source> sources = new ArrayList<>();
        check(data.has("sources") && data.get("sources").isJsonArray() && data.getAsJsonArray("sources").size() <= 5);
        for (JsonElement entry : data.getAsJsonArray("sources")) {
            check(entry.isJsonObject());
            String url = text(entry.getAsJsonObject(), "url", 4096);
            URI uri = URI.create(url);
            check("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null
                    && !url.matches(".*[\\p{Cf}\\p{Cntrl}].*"));
            sources.add(new Source(text(entry.getAsJsonObject(), "title", 1024), url));
        }
        check(draft.route() != ModelRouter.Route.SEARCH || !sources.isEmpty());
        check(data.has("usage") && data.get("usage").isJsonObject());
        JsonObject usage = data.getAsJsonObject("usage");
        String plan = text(usage, "billing", 12);
        check(Set.of("start", "pro", "byok", "credits").contains(plan));
        JsonElement charge = usage.get("costUsd");
        check(charge != null && (charge.isJsonNull() || charge instanceof JsonPrimitive p && p.isNumber()));
        BigDecimal cost = charge.isJsonNull() ? null : charge.getAsBigDecimal();
        check(cost == null || cost.signum() >= 0 && cost.scale() >= -12 && cost.scale() <= 24);
        return new SearchCard(answer, List.copyOf(sources), plan, number(usage, "inputTokens"),
                number(usage, "outputTokens"), number(usage, "credits"), cost);
    }

    private static String text(JsonObject data, String key, int max) {
        check(data.get(key) instanceof JsonPrimitive p && p.isString());
        String value = data.get(key).getAsString();
        check(!value.isBlank() && value.length() <= max);
        return value;
    }

    private static int number(JsonObject data, String key) {
        check(data.get(key) instanceof JsonPrimitive p && p.isNumber());
        int value = data.get(key).getAsBigDecimal().intValueExact();
        check(value >= 0);
        return value;
    }

    private static void check(boolean ok) {
        if (!ok) throw new IllegalArgumentException();
    }
}
