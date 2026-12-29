package net.skynes.neronos;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.SystemClock;

import java.util.UUID;
import java.util.function.BooleanSupplier;

import static net.skynes.neronos.TaskQueue.Snapshot;
import static net.skynes.neronos.TaskQueue.State;

/** Execution checkpoints for the fixed battery → torch-on plan, independent of optional history. */
final class TaskStore extends SQLiteOpenHelper {
    static final int CAPACITY = 8;
    static final long RETENTION_MS = 24 * 60 * 60_000L;
    static final long TASK_MS = 60_000L;

    // The owner is unique to one in-memory run. Snapshots never reconstruct a dispatchable Step.
    record Step(UUID id, UUID owner, UUID torchCall, long started) {
        boolean live(long now) {
            return now >= started && now - started < TASK_MS;
        }

        boolean live(long shown, long now) {
            return live(now) && shown >= started && now >= shown && now - shown < TaskJournal.APPROVAL_MS;
        }
    }

    TaskStore(Context context) { super(context, "local-execution.db", null, 1); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE tasks (id TEXT PRIMARY KEY NOT NULL, owner TEXT NOT NULL, "
                + "torch_call TEXT UNIQUE NOT NULL, started INTEGER NOT NULL, phase TEXT NOT NULL, "
                + "purge_after INTEGER NOT NULL)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unsupported task store version");
    }

    boolean begin(Step step) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            long wall = System.currentTimeMillis(); // Only used for retention, never for consent.
            purge(db, wall);
            ContentValues row = new ContentValues();
            row.put("id", step.id.toString());
            row.put("owner", step.owner.toString());
            row.put("torch_call", step.torchCall.toString());
            row.put("started", step.started);
            row.put("phase", "READING");
            row.put("purge_after", wall + RETENTION_MS);
            if (db.insertWithOnConflict("tasks", null, row, SQLiteDatabase.CONFLICT_IGNORE) == -1) {
                return false;
            }
            db.execSQL("DELETE FROM tasks WHERE rowid NOT IN "
                    + "(SELECT rowid FROM tasks ORDER BY rowid DESC LIMIT " + CAPACITY + ")");
            db.setTransactionSuccessful();
            return true;
        } finally {
            db.endTransaction();
        }
    }

    boolean readFinished(Step step, boolean ok) {
        return transition(step, "phase='READING'", ok ? "READY" : State.ERROR.name());
    }

    boolean claim(Step step, long shown, BooleanSupplier consumeApproval) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            if (!step.live(shown, SystemClock.elapsedRealtime())) {
                transition(step, "phase='READY'", State.EXPIRED.name());
                db.setTransactionSuccessful();
                return false;
            }
            // Reserve first. Only the winner gets to consume consent. A failed check or exception
            // rolls back this write. From commit until a receipt, even a crash before dispatch must
            // be reported as unknown: the caller may already have made the external call.
            if (!transition(step, "phase='READY'", State.UNKNOWN.name()) || !consumeApproval.getAsBoolean()) {
                return false;
            }
            db.setTransactionSuccessful();
            return true;
        } finally {
            db.endTransaction();
        }
    }

    boolean finish(Step step, State result, boolean handedOff) {
        if (handedOff) {
            // Stop cannot retract a call or invent its outcome. A later matching receipt may settle it.
            if (result == State.CANCELLED || result == State.EXPIRED) return false;
            return transition(step, "phase='UNKNOWN'", result.name());
        }
        if (result != State.CANCELLED && result != State.EXPIRED && result != State.ERROR) return false;
        // Stop can race the commit while its callback is still waiting on the main thread.
        return transition(step, "phase IN ('READING','READY','UNKNOWN')", result.name());
    }

    private boolean transition(Step step, String from, String next) {
        ContentValues values = new ContentValues();
        values.put("phase", next);
        return getWritableDatabase().update("tasks", values,
                "id=? AND owner=? AND torch_call=? AND started=? AND " + from,
                new String[]{step.id.toString(), step.owner.toString(), step.torchCall.toString(),
                        Long.toString(step.started)}) == 1;
    }

    Snapshot latest() {
        SQLiteDatabase db = getWritableDatabase();
        purge(db, System.currentTimeMillis());
        try (Cursor row = db.rawQuery("SELECT id,phase FROM tasks ORDER BY rowid DESC LIMIT 1", null)) {
            if (!row.moveToFirst()) return null;
            String phase = row.getString(1);
            State state = switch (phase) {
                case "READING", "READY" -> State.RESTART;
                default -> State.valueOf(phase);
            };
            return new Snapshot(UUID.fromString(row.getString(0)), state);
        }
    }

    private static void purge(SQLiteDatabase db, long wall) {
        db.delete("tasks", "purge_after <= ?", new String[]{Long.toString(wall)});
    }
}
