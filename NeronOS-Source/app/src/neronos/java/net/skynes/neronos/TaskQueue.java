package net.skynes.neronos;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import com.f2p.neron.R;

import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

import static net.skynes.neronos.LocalTools.Reply;
import static net.skynes.neronos.TaskJournal.Outcome;
import static net.skynes.neronos.TaskStore.Step;

/** One foreground two-step plan. Calls and callbacks run on main, except for consumeApproval. */
final class TaskQueue {
    enum State { RESTART, CANCELLED, EXPIRED, UNKNOWN, REQUESTED, DONE, ERROR }
    record Snapshot(UUID id, State state) {}

    // A new Activity's recovery read follows any writes already queued by the previous Activity.
    private static final Executor IO = Executors.newSingleThreadExecutor();
    private final Context app;
    private volatile Step active;
    private TaskPlan plan;
    private boolean ready, handedOff;

    TaskQueue(Context context) { app = context.getApplicationContext(); }

    void start(UUID id, UUID readCallId, UUID torchCallId, Consumer<Reply> callback) {
        Reply failure = new Reply(Outcome.ERROR, app.getString(R.string.local_failure));
        if (active != null || readCallId.equals(torchCallId)) {
            app.getMainExecutor().execute(() -> callback.accept(failure));
            return;
        }
        Step step = new Step(id, UUID.randomUUID(), torchCallId, SystemClock.elapsedRealtime());
        plan = TaskPlan.of(LocalCommand.BATTERY, LocalCommand.LIGHT_ON);
        if (!plan.start()) {
            app.getMainExecutor().execute(() -> callback.accept(failure));
            return;
        }
        active = step;
        AmbientEvents.step(app, plan);
        ready = handedOff = false;
        io(store -> {
            if (!store.begin(step) || active != step) return failure;
            if (!step.live(SystemClock.elapsedRealtime())) return expired();
            Reply reply = LocalTools.execute(app, readCallId, LocalCommand.BATTERY);
            return store.readFinished(step, reply.outcome() == Outcome.DONE) ? reply : failure;
        }, failure, reply -> {
            if (active != step) {
                callback.accept(new Reply(Outcome.CANCELLED, app.getString(R.string.local_stopped)));
                return;
            }
            if (!step.live(SystemClock.elapsedRealtime())) reply = expired();
            if (reply.outcome() != Outcome.DONE) finish(id, reply.outcome());
            else {
                if (!plan.finish(true) || !plan.requestConfirmation()) {
                    finish(id, Outcome.ERROR);
                    callback.accept(failure);
                    return;
                }
                AmbientEvents.send(app, "waiting");
                ready = true;
            }
            callback.accept(reply);
        });
    }

    // consumeApproval checks the exact policy binding on IO in the claim transaction. Only the
    // winning callback may dispatch torchCallId, synchronously on main after the foreground check.
    void claim(UUID id, UUID torchCallId, long shownElapsedMs, BooleanSupplier consumeApproval,
               Consumer<Boolean> callback) {
        Step step = active;
        if (step == null || !ready || handedOff || !step.id().equals(id) || !step.torchCall().equals(torchCallId)) {
            app.getMainExecutor().execute(() -> callback.accept(false));
            return;
        }
        io(store -> store.claim(step, shownElapsedMs, () -> active == step && consumeApproval.getAsBoolean()),
                false, claimed -> {
                    if (!claimed || active != step) {
                        callback.accept(false);
                        return;
                    }
                    // Stop or expiry while waiting for the main looper must also prevent the call.
                    if (!step.live(shownElapsedMs, SystemClock.elapsedRealtime())) {
                        finish(id, Outcome.EXPIRED);
                        callback.accept(false);
                        return;
                    }
                    if (!plan.confirm()) {
                        finish(id, Outcome.ERROR);
                        callback.accept(false);
                        return;
                    }
                    handedOff = true;
                    AmbientEvents.step(app, plan);
                    callback.accept(true);
                });
    }

    void stop(UUID id) { finish(id, Outcome.CANCELLED); }

    void finish(UUID id, Outcome outcome) {
        Step step = active;
        if (step == null || !step.id().equals(id)) return;
        active = null;
        boolean sent = handedOff;
        if (plan != null && outcome != Outcome.INTERRUPTED) plan.finish(outcome == Outcome.DONE || outcome == Outcome.REQUESTED);
        if (outcome == Outcome.CANCELLED || outcome == Outcome.EXPIRED) plan.cancel();
        plan = null;
        State result = switch (outcome) {
            case DONE -> State.DONE;
            case REQUESTED -> State.REQUESTED;
            case EXPIRED -> State.EXPIRED;
            case CANCELLED, INTERRUPTED -> State.CANCELLED;
            default -> State.ERROR;
        };
        AmbientEvents.send(app, result == State.DONE ? "done" : result == State.ERROR ? "error" : "idle");
        io(store -> store.finish(step, result, sent), false, null);
    }

    void latest(Consumer<Snapshot> callback) { io(TaskStore::latest, null, callback); }

    private Reply expired() { return new Reply(Outcome.EXPIRED, app.getString(R.string.local_expired)); }

    private <T> void io(Function<TaskStore, T> action, T fallback, Consumer<T> callback) {
        IO.execute(() -> {
            T result;
            try (TaskStore store = new TaskStore(app)) {
                result = action.apply(store);
            } catch (RuntimeException unavailable) {
                // A failed commit never authorizes a call. A missing final write stays UNKNOWN.
                Log.w("TaskQueue", "Could not read or write a local execution checkpoint");
                result = fallback;
            }
            if (callback != null) {
                T value = result;
                app.getMainExecutor().execute(() -> callback.accept(value));
            }
        });
    }
}
