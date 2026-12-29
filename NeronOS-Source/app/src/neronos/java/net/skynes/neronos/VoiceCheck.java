package net.skynes.neronos;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** One pass through D07. No audio, transcript, device identifier or application names enter a row. */
final class VoiceCheck {
    enum Phase { OFF, SETUP, READY, CAPTURE, EXECUTION, SPEECH, REVIEW, SUMMARY }
    enum Result { VERIFIED, NOT_VERIFIED, MISMATCH, CAPTURE_ERROR, TOOL_ERROR, NO_SPEECH,
        EXPIRED, DENIED, STOPPED, USB_CHANGED, NETWORK_CHANGED, BACKGROUND }
    record Step(String phrase, LocalCommand action) {}
    record Row(int number, LocalCommand recognized, long decodeMs, Result result) {}
    static final List<Step> STEPS = List.of(
            new Step("заряд", LocalCommand.BATTERY),
            new Step("включи фонарик", LocalCommand.LIGHT_ON),
            new Step("выключи фонарик", LocalCommand.LIGHT_OFF),
            new Step("открой приложение", LocalCommand.APPS),
            new Step("какой заряд", LocalCommand.BATTERY),
            new Step("сколько заряда", LocalCommand.BATTERY),
            new Step("включи фонарик", LocalCommand.LIGHT_ON),
            new Step("выключи фонарик", LocalCommand.LIGHT_OFF),
            new Step("покажи приложения", LocalCommand.APPS),
            new Step("уровень заряда", LocalCommand.BATTERY));

    record Conditions(boolean usb, boolean played, boolean offline, boolean camera, boolean voice) {
        boolean ready() { return usb && played && offline && camera && voice; }
    }

    private final List<Row> rows = new ArrayList<>();
    private Phase phase = Phase.OFF;
    private Result interruption;
    private UUID attempt;
    private LocalCommand command;
    private long decoding;

    Phase phase() { return phase; }
    boolean open() { return phase != Phase.OFF; }
    boolean running() { return open() && phase != Phase.SETUP && phase != Phase.SUMMARY; }
    boolean owns(UUID id) { return id != null && id.equals(attempt); }
    int completed() { return rows.size(); }
    int correct() { return (int) rows.stream().filter(r -> r.result == Result.VERIFIED).count(); }
    List<Row> results() { return List.copyOf(rows); }
    Step next() { return STEPS.get(completed()); }
    Result interruption() { return interruption; }
    boolean targetReached() {
        return interruption == null && completed() == STEPS.size() && correct() >= 9;
    }

    void setup() {
        if (open()) return;
        rows.clear();
        interruption = null;
        phase = Phase.SETUP;
    }

    boolean start(Conditions conditions) {
        if (phase != Phase.SETUP || !conditions.ready()) return false;
        phase = Phase.READY;
        return true;
    }

    boolean begin(UUID id) {
        if (phase != Phase.READY || id == null) return false;
        attempt = id;
        command = LocalCommand.UNKNOWN;
        decoding = -1;
        phase = Phase.CAPTURE;
        return true;
    }

    /** Compare after normal recognition. The expected phrase is never sent to the recognizer. */
    boolean recognize(UUID id, LocalCommand heard, long ms) {
        if (!owns(id) || phase != Phase.CAPTURE) return false;
        command = heard;
        decoding = ms;
        if (heard != next().action()) {
            append(Result.MISMATCH);
            return false;
        }
        phase = Phase.EXECUTION;
        return true;
    }

    boolean executed(UUID id, TaskJournal.Outcome outcome) {
        if (!owns(id)) return false;
        if (phase == Phase.CAPTURE) {
            append(Result.CAPTURE_ERROR);
            return false;
        }
        if (phase != Phase.EXECUTION) return false;
        TaskJournal.Outcome expected = command == LocalCommand.APPS
                ? TaskJournal.Outcome.CHOOSER : TaskJournal.Outcome.DONE;
        if (outcome != expected) {
            append(switch (outcome) {
                case EXPIRED -> Result.EXPIRED;
                case DENIED -> Result.DENIED;
                default -> Result.TOOL_ERROR;
            });
            return false;
        }
        phase = Phase.SPEECH;
        return true;
    }

    void spoken(UUID id, boolean finished) {
        if (!owns(id) || phase != Phase.SPEECH) return;
        if (finished) phase = Phase.REVIEW;
        else append(Result.NO_SPEECH);
    }

    void rate(boolean correctAndAudible) {
        if (phase == Phase.REVIEW) append(correctAndAudible ? Result.VERIFIED : Result.NOT_VERIFIED);
    }

    void interrupt(Result reason) {
        if (!running()) return;
        if (reason != Result.STOPPED && reason != Result.BACKGROUND
                && reason != Result.USB_CHANGED && reason != Result.NETWORK_CHANGED) {
            throw new IllegalArgumentException("Invalid interruption reason");
        }
        interruption = reason;
        if (attempt != null) append(reason);
        phase = Phase.SUMMARY;
    }

    void close() {
        if (running()) throw new IllegalStateException("Stop the current run first");
        phase = Phase.OFF;
        rows.clear();
        interruption = null;
    }

    private void append(Result result) {
        rows.add(new Row(completed() + 1, command, decoding, result));
        attempt = null;
        phase = completed() == STEPS.size() ? Phase.SUMMARY : Phase.READY;
    }

    /** The only free values here are the app build and the Android API level. */
    String report(int build, int sdk) {
        if (phase != Phase.SUMMARY) throw new IllegalStateException("Run is still open");
        StringBuilder text = new StringBuilder("NeronOS · D07 · сборка ").append(build)
                .append(" · Android API ").append(sdk).append('\n')
                .append("Microphone preflight confirmed (USB optional), airplane mode on, no active network.\n")
                .append("Подтверждено пользователем — ").append(correct()).append('/').append(STEPS.size())
                .append("\nСерия — ").append(interruption == null ? "COMPLETED" : interruption.name())
                .append("\nПорог 9 из 10 — ").append(targetReached() ? "YES" : "NO")
                .append("\nОстановку и блокировку экрана проверяют отдельно. Время указано только для распознавания.\n\n")
                .append("Шаг\tЗадание\tРаспознано\tмс\tРезультат\n");
        for (Row row : rows) {
            text.append(row.number).append('\t').append(STEPS.get(row.number - 1).action())
                    .append('\t').append(row.recognized).append('\t')
                    .append(row.decodeMs >= 0 ? Long.toString(row.decodeMs) : "-")
                    .append('\t').append(row.result).append('\n');
        }
        return text.toString();
    }
}
