package net.skynes.neronos;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import net.skynes.neronos.localai.LocalModelCatalog;
import net.skynes.neronos.localai.LocalModelSpec;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class LocalChats extends SQLiteOpenHelper {
    private static final String AUTO = "auto:";

    LocalChats(Context context) {
        super(context, new File(context.getNoBackupFilesDir(), "local-chats.db").getPath(), null, 1);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE turns (seq INTEGER PRIMARY KEY, chat TEXT NOT NULL, model TEXT NOT NULL, question TEXT NOT NULL, reply TEXT NOT NULL)");
        db.execSQL("CREATE INDEX conversation ON turns(chat, seq)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int previous, int next) { throw new IllegalStateException(); }

    void append(UUID chat, LocalModelSpec model, String question, String reply) {
        append(chat, model, false, question, reply);
    }

    void append(UUID chat, LocalModelSpec model, boolean automatic, String question, String reply) {
        String key = automatic ? AUTO + (model == null ? "" : model.id()) : model.id();
        getWritableDatabase().execSQL("INSERT INTO turns(chat,model,question,reply) VALUES(?,?,?,?)",
                new Object[]{chat.toString(), key, question, reply});
    }

    void delete(UUID chat) {
        getWritableDatabase().delete("turns", "chat=?", new String[]{chat.toString()});
    }

    List<DragonThread.Entry> list(int page) {
        var entries = new ArrayList<DragonThread.Entry>();
        try (var rows = getReadableDatabase().rawQuery("SELECT chat, substr(question,1,80) FROM turns JOIN "
                + "(SELECT min(seq) first_seq,max(seq) last_seq FROM turns GROUP BY chat) ON seq=first_seq "
                + "ORDER BY last_seq DESC LIMIT 60 OFFSET ?", new String[]{String.valueOf((page - 1) * 60)})) {
            while (rows.moveToNext()) entries.add(new DragonThread.Entry(UUID.fromString(rows.getString(0)), rows.getString(1)));
        }
        return entries;
    }

    DragonThread open(UUID id) {
        var thread = new DragonThread();
        thread.localId = id;
        try (var rows = getReadableDatabase().rawQuery("SELECT model,question,reply FROM turns WHERE chat=? ORDER BY seq",
                new String[]{id.toString()})) {
            while (rows.moveToNext()) {
                String key = rows.getString(0);
                thread.automatic = key.startsWith(AUTO);
                if (thread.automatic) key = key.substring(AUTO.length());
                thread.model = thread.automatic && key.isEmpty() ? null : LocalModelCatalog.byId(key);
                thread.turns.add(new DragonThread.Turn(rows.getString(1), false, rows.getString(2)));
            }
        }
        if (thread.turns.isEmpty()) throw new IllegalStateException();
        return thread;
    }
}
