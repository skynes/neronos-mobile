package net.skynes.neronos;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Only whole, explicitly supported utterances can select an action. */
public enum LocalCommand {
    BATTERY("заряд", "какой заряд", "сколько заряда", "уровень заряда"),
    TIME("время", "который час", "сколько времени", "сколько сейчас времени"),
    DATE("дата", "какая сегодня дата", "какое сегодня число", "какой сегодня день"),
    STORAGE("сколько свободного места", "сколько места осталось", "свободное место"),
    LIGHT_ON("включи фонарик"),
    LIGHT_OFF("выключи фонарик"),
    LIGHT_CHOICE("фонарик"),
    WIFI_ON("включи вай фай", "включи вайфай", "включи wi-fi", "включи wifi"),
    WIFI_OFF("выключи вай фай", "выключи вайфай", "выключи wi-fi", "выключи wifi"),
    BLUETOOTH_ON("включи блютуз", "включи блютус", "включи bluetooth"),
    BLUETOOTH_OFF("выключи блютуз", "выключи блютус", "выключи bluetooth"),
    DND_ON("включи режим не беспокоить", "включи не беспокоить"),
    DND_OFF("выключи режим не беспокоить", "выключи не беспокоить"),
    POWER_SAVE_ON("включи энергосбережение", "включи экономию заряда"),
    POWER_SAVE_OFF("выключи энергосбережение", "выключи экономию заряда"),
    BRIGHTNESS_UP("увеличь яркость", "сделай ярче"),
    BRIGHTNESS_DOWN("уменьши яркость", "сделай темнее"),
    ROTATION_ON("включи автоповорот", "включи поворот"),
    ROTATION_OFF("выключи автоповорот", "выключи поворот"),
    TIMEOUT_SHORT("поставь тайм аут на минуту", "тайм аут на минуту"),
    VOLUME_UP("увеличь громкость", "сделай громче", "прибавь звук"),
    VOLUME_DOWN("уменьши громкость", "сделай тише", "убавь звук"),
    APPS("открой приложение", "открой приложения", "покажи приложения"),
    ALARM("будильник", "поставь будильник", "будильники", "открой будильники"),
    PLAY_MUSIC("включи музыку", "продолжи музыку", "продолжи воспроизведение"),
    PAUSE_MUSIC("пауза", "поставь музыку на паузу", "останови музыку"),
    NEXT_TRACK("следующий трек", "следующая песня"),
    PREVIOUS_TRACK("предыдущий трек", "предыдущая песня"),
    JAZZ("джаз в спотифай", "включи джаз в спотифай", "включи джаз в spotify", "открой джаз"),
    RADIO("открой радио один", "включи радио один", "радио один", "включи bbc radio 1",
            "включи би би си радио один"),
    MOVIE("включи фильм", "найди фильм", "поиск фильма"),
    UNKNOWN();

    private final List<String> phrases;

    LocalCommand(String... phrases) { this.phrases = List.of(phrases); }

    static String normalizeCommand(String text) {
        return text.trim().toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll(" +", " ")
                .replaceFirst("^нерон,? ", "").replaceFirst("[.!?]$", "");
    }

    public static LocalCommand parse(String text) {
        if (text == null || text.length() > 120) return UNKNOWN;
        return parseNormalized(normalizeCommand(text));
    }

    static LocalCommand parseNormalized(String normalized) {
        for (LocalCommand action : values()) {
            if (action.phrases.contains(normalized)) return action;
        }
        return UNKNOWN;
    }

    // The small Russian Vosk 0.22 vocabulary lacks the brand as one word.
    // Limit the pronunciation mapping to these complete utterances.
    public static String fromSpeech(String text) {
        if (text == null) return "";
        return switch (normalizeCommand(text)) {
            case "включи джаз в споты фай", "джаз в споты фай", "открой споты фай" ->
                    text.replace("споты фай", "спотифай");
            default -> text;
        };
    }

    /** Keep the optional transcript separate from the only request eligible for dispatch. */
    public record Speech(String text, LocalRequest request) {
        LocalRequest guidedRequest() {
            // D07 permits only the original complete, fixed commands. Never undo a veto.
            return request.query() == null && request.alarm() == null ? request : LocalRequest.plain(UNKNOWN);
        }
    }

    private static boolean needsVerification(LocalCommand command) {
        return switch (command) {
            case ALARM, LIGHT_ON, LIGHT_OFF, LIGHT_CHOICE, WIFI_ON, WIFI_OFF,
                    BLUETOOTH_ON, BLUETOOTH_OFF, DND_ON, DND_OFF, BRIGHTNESS_UP, BRIGHTNESS_DOWN,
                    ROTATION_ON, ROTATION_OFF, TIMEOUT_SHORT, VOLUME_UP, VOLUME_DOWN -> true;
            default -> false;
        };
    }

    public static boolean needsVerification(String first) {
        return needsVerification(LocalRequest.parse(fromSpeech(first)).command());
    }

    /** Unrestricted decoding can veto a proposal, never add a command or change its arguments. */
    public static Speech verifySpeech(String first, String second) {
        String text = fromSpeech(first);
        LocalRequest proposal = LocalRequest.parse(text);
        if (needsVerification(proposal.command())) {
            LocalRequest check = LocalRequest.parse(second);
            if (check.issue() == LocalRequest.Issue.CANCELLED) return new Speech(text, check);
            if (!proposal.equals(check)) {
                LocalRequest.Issue issue = proposal.command() == ALARM
                        ? LocalRequest.Issue.ALARM_TIME : LocalRequest.Issue.MISMATCH;
                return new Speech(text, LocalRequest.rejected(issue));
            }
        }
        return new Speech(text, proposal);
    }

    public static Speech verifySpeech(String language, String first, String second) {
        if (first == null) first = "";
        LocalRequest proposal = CommandPhrases.parse(language, first);
        LocalRequest check = CommandPhrases.parse(language, second);
        if (proposal.issue() == LocalRequest.Issue.CANCELLED) return new Speech(first, proposal);
        if (check.issue() == LocalRequest.Issue.CANCELLED) return new Speech("", check);
        if (!proposal.equals(check) || (proposal.command() == UNKNOWN && !first.equals(second))) {
            return new Speech("", LocalRequest.rejected(LocalRequest.Issue.MISMATCH));
        }
        return new Speech(first, proposal);
    }

    public static List<String> grammar() {
        List<String> words = new ArrayList<>();
        for (LocalCommand action : values()) words.addAll(action.phrases);
        words.removeIf(s -> s.matches(".*[a-z0-9].*"));
        LocalRequest.addGrammar(words);
        words.addAll(List.of("нерон поставь будильник на семь тридцать завтра",
                "нерон открой камеру", "нерон включи музыку", "нерон заряд"));
        words.replaceAll(phrase -> phrase.replace("спотифай", "споты фай"));
        // Preserve negation and unknown speech instead of forcing a valid command.
        words.addAll(List.of("не включи фонарик", "не включай фонарик", "не выключай фонарик",
                "не выключи фонарик", "не открывай приложение", "не включай музыку", "не ставь будильник",
                "не включай вай фай", "не выключай вай фай", "не включай блютуз", "не выключай блютуз",
                "не делай громче", "не делай тише", "стоп", "отмена", "и", "[unk]"));
        // Preserve unsupported dates, time qualifiers and corrections for a clarification.
        words.addAll(List.of("вчера", "послезавтра", "утра", "вечера", "ночи", "дня", "через",
                "минут", "часа", "часов", "каждый", "день", "будням", "ежедневно", "отмени"));
        return words;
    }
}
