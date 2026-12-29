package net.skynes.neronos;

import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import net.skynes.neronos.localai.LocalModelCatalog;

import java.util.ArrayList;
import java.util.UUID;

final class DragonThread {
    record Turn(String question, boolean photo, String reply) {}
    record LocalDraft(String question, String screen) {}

    final NeronAccountChat account;
    UUID localId;
    boolean automatic;
    net.skynes.neronos.localai.LocalModelSpec model;
    DragonThread() { this(new NeronAccountChat()); }
    DragonThread(NeronAccountChat account) { this.account = account; }
    record Entry(UUID id, String title) {}
    final ArrayList<Turn> turns = new ArrayList<>();
    String draft = "";

    String homeModelId() {
        return localId == null ? "cloud" : automatic ? "local-auto" : model.id();
    }

    static DragonThread newHomeChat(String selection) {
        var chat = new DragonThread();
        if ("cloud".equals(selection)) return chat;
        chat.localId = UUID.randomUUID();
        chat.model = LocalModelCatalog.all().stream().filter(spec -> spec.id().equals(selection)).findFirst().orElse(null);
        chat.automatic = chat.model == null;
        return chat;
    }

    private static Object pending;
    private static String ticket;
    private static long expires;

    static Intent transfer(Intent target, Object value) {
        clear();
        String token = UUID.randomUUID().toString();
        ticket = token;
        pending = value;
        expires = SystemClock.elapsedRealtime() + 5000;
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (token.equals(ticket)) clear();
        }, 5000);
        return target.putExtra("dragonTicket", token);
    }

    static <Payload> Payload take(Intent intent, Class<Payload> type) {
        if (ticket == null || !ticket.equals(intent.getStringExtra("dragonTicket"))) return null;
        boolean valid = SystemClock.elapsedRealtime() < expires && type.isInstance(pending);
        Object value = valid ? pending : null;
        if (valid) pending = null;
        clear();
        return type.cast(value);
    }

    private static void clear() {
        if (pending instanceof net.skynes.neronos.vision.VisionProvider.Frame frame) frame.close();
        pending = null;
        ticket = null;
    }
}
