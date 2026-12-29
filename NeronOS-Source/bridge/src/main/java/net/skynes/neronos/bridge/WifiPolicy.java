package net.skynes.neronos.bridge;

import java.nio.charset.StandardCharsets;

public final class WifiPolicy {
    private WifiPolicy() {}

    public static boolean validSsid(String value) {
        return value != null && !value.isBlank() && !value.equals("<unknown ssid>")
                && StandardCharsets.UTF_8.newEncoder().canEncode(value) && value.getBytes(StandardCharsets.UTF_8).length <= 32
                && value.codePoints().noneMatch(point -> Character.isISOControl(point) || Character.getType(point) == Character.FORMAT);
    }

    public static boolean validPassword(String value) {
        return value != null && value.matches("[ -~]{8,63}");
    }

    public static String unquote(String value) {
        if (value == null || value.length() < 2 || value.charAt(0) != 34 || value.charAt(value.length() - 1) != 34) return null;
        String ssid = value.substring(1, value.length() - 1);
        return validSsid(ssid) ? ssid : null;
    }
}
