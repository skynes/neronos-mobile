package net.skynes.neronos;

import java.util.ArrayList;
import java.util.List;

/** Main-thread plan state machine. Effects are executed by a separate broker only after a step is confirmed. */
final class TaskPlan {
    enum State { PENDING, RUNNING, WAITING_CONFIRMATION, UNKNOWN, DONE, FAILED, CANCELLED }
    enum Recovery { RETRY, COMPLETE, CANCEL }
    record Step(int index, LocalCommand command, State state, boolean sensitive) {}
    record Checkpoint(List<LocalCommand> commands, List<State> states, int cursor) {}

    private final List<LocalCommand> commands;
    private final boolean[] sensitive;
    private final State[] states;
    private int cursor = -1;

    private TaskPlan(List<LocalCommand> commands) {
        if (commands == null || commands.isEmpty() || commands.size() > 16
                || commands.stream().anyMatch(command -> command == null)) {
            throw new IllegalArgumentException("invalid plan");
        }
        this.commands = List.copyOf(commands);
        this.sensitive = new boolean[commands.size()];
        this.states = new State[commands.size()];
        for (int i = 0; i < states.length; i++) states[i] = State.PENDING;
        for (int i = 0; i < commands.size(); i++) sensitive[i] = requiresConfirmation(commands.get(i));
    }

    static TaskPlan of(LocalCommand... commands) { return new TaskPlan(List.of(commands)); }
    static TaskPlan of(List<LocalCommand> commands) { return new TaskPlan(commands); }

    static TaskPlan restore(Checkpoint checkpoint) {
        if (checkpoint == null || checkpoint.commands() == null || checkpoint.states() == null
                || checkpoint.states().size() != checkpoint.commands().size()) {
            throw new IllegalArgumentException("invalid checkpoint");
        }
        TaskPlan plan = new TaskPlan(checkpoint.commands());
        int cursor = checkpoint.cursor();
        if (cursor < -1 || cursor > plan.states.length) {
            throw new IllegalArgumentException("invalid cursor");
        }
        for (int i = 0; i < plan.states.length; i++) {
            State state = checkpoint.states().get(i);
            if (state == null || !validCheckpointState(state, i, cursor, plan.states.length)) {
                throw new IllegalArgumentException("invalid state");
            }
            plan.states[i] = state;
        }
        plan.cursor = cursor;
        return plan;
    }

    private static boolean validCheckpointState(State state, int index, int cursor, int size) {
        if (cursor == -1) return state == State.PENDING;
        if (cursor < size) {
            if (index < cursor) return state == State.DONE;
            if (index == cursor) {
                return state == State.RUNNING || state == State.WAITING_CONFIRMATION
                        || state == State.UNKNOWN;
            }
            return state == State.PENDING;
        }
        if (index < size - 1) return state == State.DONE;
        return state == State.DONE || state == State.FAILED || state == State.CANCELLED;
    }

    boolean start() {
        if (cursor != -1) return false;
        cursor = 0;
        states[cursor] = State.RUNNING;
        return true;
    }

    boolean requestConfirmation() {
        if (!active() || states[cursor] != State.RUNNING || !sensitive[cursor]) return false;
        states[cursor] = State.WAITING_CONFIRMATION;
        return true;
    }

    boolean confirm() {
        if (!active() || states[cursor] != State.WAITING_CONFIRMATION) return false;
        states[cursor] = State.RUNNING;
        return true;
    }

    boolean finish(boolean success) {
        if (!active() || states[cursor] != State.RUNNING) return false;
        states[cursor] = success ? State.DONE : State.FAILED;
        if (!success || cursor + 1 == states.length) {
            cursor = states.length;
            return true;
        }
        cursor++;
        states[cursor] = State.RUNNING;
        return true;
    }

    boolean markUnknown() {
        if (!active() || states[cursor] != State.RUNNING) return false;
        states[cursor] = State.UNKNOWN;
        return true;
    }

    boolean recover(Recovery recovery) {
        if (!active() || states[cursor] != State.UNKNOWN || recovery == null) return false;
        switch (recovery) {
            case RETRY -> states[cursor] = State.RUNNING;
            case COMPLETE -> {
                states[cursor] = State.DONE;
                if (cursor + 1 == states.length) {
                    cursor = states.length;
                } else {
                    cursor++;
                    states[cursor] = State.RUNNING;
                }
            }
            case CANCEL -> {
                states[cursor] = State.CANCELLED;
                cursor = states.length;
            }
        }
        return true;
    }

    boolean cancel() {
        if (!active()) return false;
        states[cursor] = State.CANCELLED;
        cursor = states.length;
        return true;
    }

    boolean active() { return cursor >= 0 && cursor < states.length; }
    boolean done() { return cursor == states.length; }
    int index() { return cursor; }
    Step current() {
        if (!active()) return null;
        return new Step(cursor, commands.get(cursor), states[cursor], sensitive[cursor]);
    }
    List<Step> snapshot() {
        List<Step> result = new ArrayList<>();
        for (int i = 0; i < states.length; i++) result.add(new Step(i, commands.get(i), states[i], sensitive[i]));
        return List.copyOf(result);
    }
    Checkpoint checkpoint() { return new Checkpoint(commands, List.of(states), cursor); }

    private static boolean requiresConfirmation(LocalCommand command) {
        return switch (command) {
            case ALARM, LIGHT_ON, LIGHT_OFF, LIGHT_CHOICE, WIFI_ON, WIFI_OFF,
                    BLUETOOTH_ON, BLUETOOTH_OFF, DND_ON, DND_OFF, POWER_SAVE_ON, POWER_SAVE_OFF,
                    BRIGHTNESS_UP, BRIGHTNESS_DOWN,
                    ROTATION_ON, ROTATION_OFF, TIMEOUT_SHORT, VOLUME_UP, VOLUME_DOWN -> true;
            default -> false;
        };
    }
}
