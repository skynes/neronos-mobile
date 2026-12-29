package net.skynes.neronos.voice;

import net.skynes.neronos.LocalCommand;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** One explicitly armed, foreground session. Only read-only questions can reach the dispatcher. */
public final class VoiceTurns {
    public static final int LIMIT = 3;
    public static final long TIMEOUT_MS = 60_000;
    public enum Decision { ASK, ANSWER, CLARIFY, NO_WAKE, PAUSE, STOP, REJECT, IGNORE }
    private enum State { ARMED, LISTENING, REPLY, CLOSED }
    private static final Pattern NAME = Pattern.compile("^(?:эй,? )?нерон(?:,? |$)");
    private static final String PAUSE = "не слушай";
    private static final Pattern STOP = Pattern.compile("(?:^| )(?:стоп|отмена|отмени|не надо|не нужно)(?: |$)");

    private State state = State.ARMED;
    private int answers;
    private boolean clarified;
    private boolean afterName;
    private LocalCommand command = LocalCommand.UNKNOWN;
    private String lastText = "";

    static List<String> commandGrammar() {
        List<String> phrases = LocalCommand.grammar();
        phrases.add("нерон " + PAUSE);
        phrases.add("эй нерон " + PAUSE);
        return phrases;
    }

    static List<String> grammar() {
        // Include confusable names, unsupported actions and [unk] so they can be rejected.
        List<String> phrases = commandGrammar();
        phrases.addAll(List.of("нерон", "эй нерон", "нерон который час", "нерон сколько свободного места",
                "нерон какая сегодня дата", "нейрон", "мирон", "перрон", "не он", "привет",
                "не надо", "не нужно"));
        return phrases;
    }

    public boolean armed() { return state == State.ARMED; }
    public boolean replying() { return state == State.REPLY; }
    public int answers() { return answers; }
    public LocalCommand command() { return command; }
    public String lastText() { return lastText; }

    static boolean startsWithName(String text) { return NAME.matcher(text).find(); }

    private static String normalize(String text) {
        return text.trim().toLowerCase(Locale.ROOT).replaceAll(" +", " ").replaceFirst("[.!?]$", "");
    }

    /** A mention or a fragment in free dictation must remain ordinary text. */
    public static boolean requestsPause(String text) {
        String phrase = normalize(text);
        var name = NAME.matcher(phrase);
        return name.find() && phrase.substring(name.end()).equals(PAUSE);
    }

    static boolean pauseCandidate(String text) {
        return PAUSE.equals(text) || requestsPause(text);
    }

    public Decision accept(String text) {
        if (state != State.ARMED && state != State.LISTENING) return Decision.IGNORE;
        String phrase = normalize(text);
        lastText = text == null ? "" : text.trim();
        if (requestsPause(text) || (afterName && PAUSE.equals(phrase))) return end(Decision.PAUSE);
        afterName = false;
        if (STOP.matcher(phrase).find()) return end(Decision.STOP);
        var name = NAME.matcher(phrase);
        if (name.find()) {
            phrase = phrase.substring(name.end());
            if (phrase.isEmpty() && armed()) {
                afterName = true;
                state = State.LISTENING;
                return Decision.ASK;
            }
        } else if (armed()) {
            return end(Decision.NO_WAKE);
        }
        LocalCommand parsed = startsWithName(phrase) ? LocalCommand.UNKNOWN : LocalCommand.parse(phrase);
        switch (parsed) {
            case BATTERY, DATE, TIME, STORAGE -> {
                command = parsed;
                answers++;
                state = State.REPLY;
                return Decision.ANSWER;
            }
            default -> {
                if (clarified) return end(Decision.REJECT);
                clarified = true;
                state = State.REPLY;
                return Decision.CLARIFY;
            }
        }
    }

    /** The only way back to listening is an explicit acknowledgement after output ends. */
    public boolean afterReply() {
        if (state != State.REPLY) return false;
        command = LocalCommand.UNKNOWN;
        lastText = "";
        state = answers < LIMIT ? State.LISTENING : State.CLOSED;
        return state == State.LISTENING;
    }

    private Decision end(Decision result) {
        state = State.CLOSED;
        command = LocalCommand.UNKNOWN;
        lastText = "";
        return result;
    }

    public void stop() { end(Decision.STOP); }
}
