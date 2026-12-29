package net.skynes.neronos;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.widget.Toast;

import com.f2p.neron.R;
import com.f2p.neron.classes.capabilities.PolicyEngine.Source;

import java.util.ArrayList;
import java.util.List;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import static net.skynes.neronos.TaskJournal.*;

/** Optional bounded metadata log. It has no columns for arguments, message text, audio or targets. */
final class TaskArchive extends SQLiteOpenHelper {
    static final int CAPACITY = 50;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final String PREFS = "task-history-v1";

    TaskArchive(Context context) { super(context, "local-tasks.db", null, 4); }

    static boolean enabled(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("enabled", false);
    }

    static void enable(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("enabled", enabled).apply();
    }

    static void record(Context context, Event event) {
        if (enabled(context)) {
            boolean includeDailySummary = DailySummaryScheduler.enabled(context);
            run(context, archive -> archive.save(event, includeDailySummary));
        }
    }

    static void recordAlarm(Context context, LocalTurn turn, Action action, boolean done) {
        record(context, new Event(turn.id(), System.currentTimeMillis(), action,
                done ? Outcome.DONE : Outcome.ERROR, turn.source()));
    }

    static void clearDailySummary(Context context) {
        run(context, TaskArchive::clearDailyTotals);
    }

    static void load(Context context, Consumer<List<Event>> result) {
        Context app = context.getApplicationContext();
        run(app, archive -> {
            List<Event> data = archive.read();
            app.getMainExecutor().execute(() -> result.accept(data));
        });
    }

    static void loadDailySummary(Context context, long at, Consumer<DailySummary.Counts> result,
                                 Runnable unavailable) {
        Context app = context.getApplicationContext();
        IO.execute(() -> {
            DailySummary.Counts counts;
            try (TaskArchive archive = new TaskArchive(app)) {
                counts = archive.readDailySummary(at);
            } catch (RuntimeException failure) {
                app.getMainExecutor().execute(unavailable);
                return;
            }
            DailySummary.Counts data = counts;
            app.getMainExecutor().execute(() -> result.accept(data));
        });
    }

    static void clear(Context context, Runnable onCleared) {
        Context app = context.getApplicationContext();
        run(app, archive -> {
            archive.erase();
            app.getMainExecutor().execute(onCleared);
        });
    }

    private static void run(Context context, Consumer<TaskArchive> action) {
        Context app = context.getApplicationContext();
        IO.execute(() -> {
            try (TaskArchive archive = new TaskArchive(app)) {
                action.accept(archive);
            } catch (RuntimeException unavailable) {
                app.getMainExecutor().execute(() ->
                        Toast.makeText(app, R.string.history_error, Toast.LENGTH_SHORT).show());
            }
        });
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE events (id TEXT PRIMARY KEY, stamp INTEGER NOT NULL, "
                + "action TEXT NOT NULL, result TEXT NOT NULL, source TEXT NOT NULL, summary_day TEXT)");
        createDailyTotals(db);
    }

    private static void createDailyTotals(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE daily_totals (day TEXT PRIMARY KEY, total INTEGER NOT NULL, "
                + "completed INTEGER NOT NULL, attention INTEGER NOT NULL)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion == 1 && newVersion == 4) {
            db.execSQL("ALTER TABLE events RENAME TO old_events");
            onCreate(db);
            // dev04 grouped button and typed input under the same on-screen label.
            db.execSQL("INSERT INTO events (id,stamp,action,result,source) SELECT id, stamp, action, result, "
                    + "CASE WHEN voice=1 THEN 'VOICE' ELSE 'BUTTON' END FROM old_events ORDER BY rowid");
            db.execSQL("DROP TABLE old_events");
        } else if ((oldVersion == 2 || oldVersion == 3) && newVersion == 4) {
            if (oldVersion == 2) createDailyTotals(db);
            db.execSQL("ALTER TABLE events ADD COLUMN summary_day TEXT");
        } else {
            throw new IllegalStateException("Unsupported task log version");
        }
    }

    void save(Event event) {
        save(event, false);
    }

    void save(Event event, boolean includeDailySummary) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put("id", event.id().toString());
        values.put("stamp", event.time());
        values.put("action", event.action().name());
        values.put("result", event.result().name());
        values.put("source", event.source().name());
        db.beginTransaction();
        try {
            String[] key = {event.id().toString()};
            int completed = event.result() == Outcome.DONE || event.result() == Outcome.REQUESTED ? 1 : 0;
            try (Cursor previous = db.rawQuery("SELECT result,source,summary_day FROM events WHERE id=?", key)) {
                if (previous.moveToFirst()) {
                    String result = previous.getString(0);
                    if ((Outcome.INTERRUPTED.name().equals(result) || Outcome.CHOOSER.name().equals(result))
                            && event.source().name().equals(previous.getString(1))
                            && !(Outcome.CHOOSER.name().equals(result) && event.result() == Outcome.INTERRUPTED)) {
                        db.update("events", values, "id=?", key);
                        String countedDay = previous.getString(2);
                        if (includeDailySummary && countedDay != null && completed == 1) {
                            db.execSQL("UPDATE daily_totals SET completed=completed+1, attention=attention-1 WHERE day=?",
                                    new Object[]{countedDay});
                        }
                    }
                    db.setTransactionSuccessful();
                    return;
                }
            }
            String day = includeDailySummary ? dayKey(event.time()) : null;
            values.put("summary_day", day);
            db.insertOrThrow("events", null, values);
            db.execSQL("DELETE FROM events WHERE rowid NOT IN "
                    + "(SELECT rowid FROM events ORDER BY rowid DESC LIMIT " + CAPACITY + ")");
            if (includeDailySummary) {
                boolean exists;
                try (Cursor cursor = db.rawQuery("SELECT 1 FROM daily_totals WHERE day=?",
                        new String[]{day})) {
                    exists = cursor.moveToFirst();
                }
                if (!exists) {
                    ContentValues first = new ContentValues();
                    first.put("day", day);
                    first.put("total", 1);
                    first.put("completed", completed);
                    first.put("attention", 1 - completed);
                    db.insertOrThrow("daily_totals", null, first);
                } else {
                    db.execSQL("UPDATE daily_totals SET total=total+1, completed=completed+?, "
                            + "attention=attention+? WHERE day=?",
                            new Object[]{completed, 1 - completed, day});
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    List<Event> read() {
        List<Event> rows = new ArrayList<>();
        pruneDailyTotals(getWritableDatabase());
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT id,stamp,action,result,source FROM events ORDER BY rowid DESC LIMIT " + CAPACITY, null)) {
            while (cursor.moveToNext()) {
                try {
                    rows.add(new Event(UUID.fromString(cursor.getString(0)), cursor.getLong(1),
                            Action.valueOf(cursor.getString(2)), Outcome.valueOf(cursor.getString(3)),
                            Source.valueOf(cursor.getString(4))));
                } catch (IllegalArgumentException obsolete) {
                    // An older action code cannot be executed or rendered.
                }
            }
        }
        return rows;
    }

    DailySummary.Counts readDailySummary(long at) {
        SQLiteDatabase db = getWritableDatabase();
        pruneDailyTotals(db);
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT total,completed,attention FROM daily_totals WHERE day=?",
                new String[]{dayKey(at)})) {
            if (cursor.moveToFirst()) {
                return new DailySummary.Counts(cursor.getInt(0), cursor.getInt(1), cursor.getInt(2));
            }
        }
        return new DailySummary.Counts(0, 0, 0);
    }

    private static String dayKey(long stamp) {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(stamp);
    }

    private static void pruneDailyTotals(SQLiteDatabase db) {
        Calendar cutoff = Calendar.getInstance();
        cutoff.add(Calendar.DAY_OF_YEAR, -30);
        db.delete("daily_totals", "day<?", new String[]{dayKey(cutoff.getTimeInMillis())});
    }

    void erase() {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("events", null, null);
            db.delete("daily_totals", null, null);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private void clearDailyTotals() {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("daily_totals", null, null);
            db.execSQL("UPDATE events SET summary_day=NULL");
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }
}
