package net.skynes.neronos;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

record ApkRequest(String address, String expected, String target, String digest, String title) {
    ApkRequest(String address, String expected, String target, String digest) { this(address, expected, target, digest, null); }
    ApkRequest(String address, String expected, String target) { this(address, expected, target, null); }
    static final String STORE = "ru.vk.store";
    static final String GALLERY = "com.huawei.appmarket";
    static final String ALIPAY = "com.eg.android.AlipayGphone";
    static final String ALIPAY_APK = "https://t.alipayobjects.com/L1/71/100/and/alipay_wap_main.apk";

    boolean acceptsSigners(java.util.List<String> signers) {
        return !ALIPAY.equals(expected) && !ALIPAY_APK.equals(address) || signers.equals(java.util.List.of(
                "389b49f7832f53e9017923220aa85e14dfaa4886ecd7428818bf339543cf498a"));
    }
    private static final Pattern COMMAND = Pattern.compile(
            "(?iu)(?:мне нужно установить|установи|поставь|install) (?:мне )?(?:apk )?(.+)");
    private static final Pattern RUSTORE = Pattern.compile(
            "(?iu)([a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)+) (?:через|из|via) (?:rustore|рустор)");
    private static final Pattern RELEASE = Pattern.compile(
            "https://static\\.rustore\\.ru/rustore-releases/stable/RuStore-mobile-[0-9.]+\\.apk");

    static ApkRequest parse(String text) {
        if (text == null || text.length() > 4096) return null;
        var command = COMMAND.matcher(text.strip());
        if (!command.matches()) return null;
        String value = command.group(1);
        var store = RUSTORE.matcher(value);
        if (store.matches()) return new ApkRequest(null, STORE, store.group(1));
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "alipay", "ali pay", "支付宝", "алипей", "алипэй", "com.eg.android.alipaygphone" ->
                    new ApkRequest(ALIPAY_APK, ALIPAY, null);
            case "rustore", "рустор", "ру стор" -> new ApkRequest(null, STORE, null);
            case "telegram", "телеграм", "телеграмм" -> new ApkRequest(
                    "https://telegram.org/dl/android/apk", "org.telegram.messenger.web", null);
            case "f-droid", "fdroid" -> new ApkRequest("https://f-droid.org/F-Droid.apk", "org.fdroid.fdroid", null);
            default -> secure(value) ? new ApkRequest(value, null, null) : null;
        };
    }

    static boolean secure(String address) {
        try {
            var uri = URI.create(address);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && uri.getUserInfo() == null && uri.getFragment() == null;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static String release(String html) {
        var match = RELEASE.matcher(html);
        if (!match.find()) throw new IllegalArgumentException("RuStore APK unavailable");
        return match.group();
    }
}
