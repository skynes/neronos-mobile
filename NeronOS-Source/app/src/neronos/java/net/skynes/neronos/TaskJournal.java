package net.skynes.neronos;

import com.f2p.neron.classes.capabilities.ApprovalStore;
import com.f2p.neron.classes.capabilities.PolicyEngine;

import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import static com.f2p.neron.classes.capabilities.PolicyEngine.*;

/** Main-thread state. Workers may check active() and consume a bound queue approval. */
final class TaskJournal {
    static final int LIMIT = 5;
    static final long APPROVAL_MS = ApprovalStore.TTL_MS;
    enum Action { TEST, PLAY, VOICE, MANUAL, TEXT, WEB, BATTERY_TORCH, BATTERY, TIME, DATE, STORAGE,
        LIGHT_ON, LIGHT_OFF, LIGHT_CHOICE, APPS, ALARM, PLAY_MUSIC, PAUSE_MUSIC, NEXT_TRACK,
        WIFI_ON, WIFI_OFF, BLUETOOTH_ON, BLUETOOTH_OFF, DND_ON, DND_OFF,
        POWER_SAVE_ON, POWER_SAVE_OFF, VOLUME_UP, VOLUME_DOWN,
        BRIGHTNESS_UP, BRIGHTNESS_DOWN, ROTATION_ON, ROTATION_OFF, TIMEOUT_SHORT,
        PREVIOUS_TRACK, JAZZ, RADIO, MOVIE, ALARM_SET, ALARM_CANCEL, UNKNOWN }
    enum Outcome { DONE, REQUESTED, CHOOSER, DENIED, REJECTED, ERROR, EXPIRED, CANCELLED, INTERRUPTED }
    record Event(UUID id, long time, Action action, Outcome result, Source source) {
        boolean voice() { return source == Source.VOICE; }
    }

    private final ArrayDeque<Event> events = new ArrayDeque<>();
    private volatile UUID current;
    private Action action;
    private LocalTurn turn;
    private UUID call;
    private final Scope scope;
    private final ApprovalStore approvals;
    private final Consumer<Event> archive;

    TaskJournal(LongSupplier elapsedMillis) { this(elapsedMillis, event -> {}); }

    TaskJournal(LongSupplier elapsedMillis, Consumer<Event> archive) {
        this(new Scope(0, 0, UUID.randomUUID()), elapsedMillis, archive);
    }

    TaskJournal(Scope scope, LongSupplier elapsedMillis, Consumer<Event> archive) {
        this.scope = scope;
        approvals = new ApprovalStore(elapsedMillis);
        this.archive = archive;
    }

    private void checkpoint() {
        // A checkpoint without a final result is informational. Never enqueue it again.
        archive.accept(new Event(current, System.currentTimeMillis(), action, Outcome.INTERRUPTED, turn.source()));
    }

    UUID start(Action next) {
        if (current != null) throw new IllegalStateException("Task in progress");
        action = next;
        Source source = switch (next) {
            case VOICE -> Source.VOICE;
            case TEXT -> Source.TEXT;
            case WEB -> Source.TRUSTED_WEB;
            default -> Source.BUTTON;
        };
        current = UUID.randomUUID();
        turn = new LocalTurn(scope, source, current);
        call = UUID.randomUUID();
        checkpoint();
        return current;
    }

    boolean active(UUID id) { return id != null && id.equals(current); }
    boolean busy() { return current != null; }
    boolean inPlan() { return busy() && action == Action.BATTERY_TORCH; }
    UUID current() { return current; }
    LocalTurn turn() { return turn; }
    UUID call() { return call; }
    boolean needsConfirmation() { return approvals.pending(); }
    boolean expired(UUID id) { return active(id) && approvals.expired(); }

    boolean select(UUID id, LocalCommand command) {
        if (!active(id) || (action != Action.VOICE && action != Action.MANUAL
                && action != Action.TEXT && action != Action.WEB)) return false;
        if (command == LocalCommand.LIGHT_CHOICE) {
            if (turn.source() == Source.TRUSTED_WEB) return false;
            approvals.present(List.of(turn.torch(2, call, true), turn.torch(2, call, false)));
        } else if (command != LocalCommand.UNKNOWN) {
            Step step = turn.command(command, call);
            Decision decision = PolicyEngine.decide(step);
            if (decision == Decision.DENY) return false;
            if (decision == Decision.CONFIRM) approvals.present(List.of(step));
        }
        action = Action.valueOf(command.name());
        checkpoint();
        return true;
    }

    boolean selectProposal(UUID id, LocalCommand command) {
        if (!active(id) || action != Action.VOICE || command == LocalCommand.UNKNOWN
                || command == LocalCommand.LIGHT_CHOICE) return false;
        Step step = turn.command(command, call);
        if (PolicyEngine.decide(step) == Decision.DENY) return false;
        approvals.present(List.of(step));
        action = Action.valueOf(command.name());
        checkpoint();
        return true;
    }

    boolean confirm(UUID id, LocalCommand command) {
        if (!active(id) || !needsConfirmation() || action == Action.BATTERY_TORCH) return false;
        Step requested;
        if (action == Action.LIGHT_CHOICE) {
            if (command != LocalCommand.LIGHT_ON && command != LocalCommand.LIGHT_OFF) return false;
            requested = turn.torch(2, call, command == LocalCommand.LIGHT_ON);
        } else {
            if (!action.name().equals(command.name())) return false;
            requested = turn.command(command, call);
        }
        if (!approvals.consume(requested)) return false;
        action = Action.valueOf(command.name());
        checkpoint();
        return true;
    }

    long proposeTorch(Step step) {
        if (action != Action.BATTERY_TORCH || !active(step.task())
                || !turn.torch(2, call, true).equals(step)) throw new IllegalStateException("Unexpected step");
        return approvals.present(List.of(step));
    }

    // Only the store is shared with the queue worker. It compares the entire immutable step.
    boolean consumeTorch(Step step) { return approvals.consume(step); }

    boolean finish(UUID id, Outcome result) {
        if (!active(id)) return false;
        approvals.revoke();
        current = null;
        if (events.size() == LIMIT) events.removeLast();
        Event event = new Event(id, System.currentTimeMillis(), action, result, turn.source());
        turn = null;
        call = null;
        events.addFirst(event);
        archive.accept(event);
        return true;
    }

    // Returning from Android settings is a readback of the most recent panel, never a new call.
    boolean observed(UUID id, LocalCommand command) {
        Event last = events.peekFirst();
        if (busy() || last == null || !last.id.equals(id) || last.result != Outcome.CHOOSER
                || !last.action.name().equals(command.name())) return false;
        Event updated = new Event(id, last.time, last.action, Outcome.DONE, last.source);
        events.removeFirst();
        events.addFirst(updated);
        archive.accept(updated);
        return true;
    }

    List<Event> recent() { return List.copyOf(events); }
    void clear() { events.clear(); }
}
