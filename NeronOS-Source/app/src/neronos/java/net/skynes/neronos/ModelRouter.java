package net.skynes.neronos;

import java.util.Locale;
import java.util.regex.Pattern;

final class ModelRouter {
    enum Route { CHAT, SEARCH, VISION }
    enum Backend { CLOUD, LOCAL, UNAVAILABLE }
    private static final Pattern SEARCH = Pattern.compile(
            "^(найди|поищи|ищи|погугли|найти|search|find)(?:[\\s,.:!?…]|$).*", Pattern.DOTALL);

    static Backend backend(Route route, boolean cloudReady, boolean localReady) {
        if (cloudReady) return Backend.CLOUD;
        if (route == Route.CHAT && localReady) return Backend.LOCAL;
        return Backend.UNAVAILABLE;
    }

    static Route route(String text, boolean hasFrame, Route previous) {
        String normalized = text.trim().toLowerCase(Locale.ROOT);
        if (hasFrame || normalized.matches("(что это|что на фото|what is this)[?!. ]*")) return Route.VISION;
        if (previous == Route.SEARCH || SEARCH.matcher(normalized).matches()) return Route.SEARCH;
        return Route.CHAT;
    }
}
