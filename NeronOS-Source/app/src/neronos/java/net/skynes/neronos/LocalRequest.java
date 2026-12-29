package net.skynes.neronos;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Parameters live only for this foreground turn. Names never become Intents or package IDs. */
record LocalRequest(LocalCommand command, String query, AlarmTime alarm, Issue issue) {
    enum Issue { NONE, CANCELLED, ALARM_TIME, MISMATCH, UNSUPPORTED_SYSTEM_CONTROL }
    private static final Pattern COMPOUND_NAME = Pattern.compile(" (?:и|затем|потом|или|открой|запусти|включи|выключи) ");
    private static final Pattern CANCEL = Pattern.compile(
            "(?<![\\p{L}\\p{N}_])(?:стоп|отмена|отмени|передумал[аи]?|не надо|не нужно)(?![\\p{L}\\p{N}_])");
    private static final Pattern ALARM_REQUEST = Pattern.compile(
            "^(?:(?:поставь|установи|открой|запусти) )?будильник\\s");
    private static final Pattern UNSUPPORTED_SYSTEM_CONTROL = Pattern.compile(
            "(?iu)(?<![\\p{L}\\p{N}_])(?:включи|выключи|вруби|выруби|активируй|деактивируй|отключи|переключи|подключи|отсоедини|раздай|enable|disable|activate|deactivate|connect|disconnect|start|stop|turn on|turn off|switch on|switch off)(?![\\p{L}\\p{N}_])"
                    + "[^.!?]{0,60}(?:(?<![\\p{L}\\p{N}_])(?:vpn|впн|sim|hotspot|tether(?:ing)?|mobile data|cellular data)(?![\\p{L}\\p{N}_])"
                    + "|мобильн[\\p{L}]*\\s+(?:интернет|данн[\\p{L}]*)|передач[\\p{L}]*\\s+данн[\\p{L}]*"
                    + "|точк[\\p{L}]*\\s+доступ[\\p{L}]*|режим[\\p{L}]*\\s+модем[\\p{L}]*|модем[\\p{L}]*"
                    + "|раздач[\\p{L}]*\\s+интернет[\\p{L}]*|интернет[\\p{L}]*\\s+раздач[\\p{L}]*|интернет"
                    + "|сим[\\s-]?карт[\\p{L}]*)");
    private static final Map<String, Set<String>> NAMES = Map.ofEntries(
            Map.entry("камеру", Set.of("камера", "camera", "pixel camera", "камера pixel")),
            Map.entry("настройки", Set.of("настройки", "settings")),
            Map.entry("калькулятор", Set.of("калькулятор", "calculator")),
            Map.entry("карты", Set.of("карты", "maps", "google maps", "google карты")),
            Map.entry("часы", Set.of("часы", "clock")),
            Map.entry("календарь", Set.of("календарь", "calendar")),
            Map.entry("фото", Set.of("фото", "google фото", "photos", "google photos")),
            Map.entry("телеграм", Set.of("телеграм", "telegram")),
            Map.entry("ютуб", Set.of("ютуб", "youtube")),
            Map.entry("хром", Set.of("хром", "chrome")),
            Map.entry("спотифай", Set.of("спотифай", "spotify")),
            Map.entry("файлы", Set.of("файлы", "files", "files by google")));

    LocalRequest(LocalCommand command, String query, AlarmTime alarm) {
        this(command, query, alarm, Issue.NONE);
    }

    static LocalRequest plain(LocalCommand action) { return new LocalRequest(action, null, null); }

    static LocalRequest rejected(Issue issue) {
        return new LocalRequest(LocalCommand.UNKNOWN, null, null, issue);
    }

    static LocalRequest parse(String text) {
        if (text == null || text.length() > 120) return plain(LocalCommand.UNKNOWN);
        String normalized = LocalCommand.normalizeCommand(text);
        // Cancellation must win even when the remainder could be an app or movie title.
        if (CANCEL.matcher(normalized).find()) return rejected(Issue.CANCELLED);
        if (UNSUPPORTED_SYSTEM_CONTROL.matcher(normalized).find()) {
            return rejected(Issue.UNSUPPORTED_SYSTEM_CONTROL);
        }
        LocalCommand fixed = LocalCommand.parseNormalized(normalized);
        if (fixed != LocalCommand.UNKNOWN) return plain(fixed);
        AlarmTime alarm = AlarmTime.parse(normalized);
        if (alarm != null) return new LocalRequest(LocalCommand.ALARM, null, alarm);
        if (ALARM_REQUEST.matcher(normalized).find()) return rejected(Issue.ALARM_TIME);
        for (String prefix : List.of("найди фильм ", "включи фильм ")) {
            if (normalized.startsWith(prefix)) {
                String title = normalized.substring(prefix.length());
                if (title.length() <= 100 && title.matches("[\\p{L}\\p{N}][\\p{L}\\p{N} .,:!?+\\-]*")) {
                    return new LocalRequest(LocalCommand.MOVIE, title, null);
                }
                return plain(LocalCommand.UNKNOWN);
            }
        }
        for (String prefix : List.of("открой приложение ", "запусти приложение ", "открой ", "запусти ")) {
            if (!normalized.startsWith(prefix)) continue;
            String name = normalized.substring(prefix.length());
            if (name.length() <= 60 && name.matches("[\\p{L}\\p{N}][\\p{L}\\p{N} +\\-]*")
                    && !COMPOUND_NAME.matcher(name).find()) {
                return new LocalRequest(LocalCommand.APPS, name, null);
            }
            break;
        }
        return plain(LocalCommand.UNKNOWN);
    }

    static boolean matches(String query, String label) {
        if (query == null) return true;
        String key = normalize(query);
        String candidate = normalize(label);
        return !key.isEmpty() && (candidate.equals(key) || NAMES.getOrDefault(key, Set.of()).contains(candidate));
    }

    private static String normalize(String text) {
        return text.trim().toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll(" +", " ");
    }

    static void addGrammar(List<String> phrases) {
        NAMES.keySet().stream().sorted().forEach(name -> phrases.add("открой " + name));
        phrases.add("запусти калькулятор");
        AlarmTime.addGrammar(phrases);
    }
}
