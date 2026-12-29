package com.f2p.neron.classes.device;

import android.content.Context;
import android.os.UserManager;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Local provisioning only. No network, command, supplied path, credentials or launch capability. */
public final class OsMediaDelivery {
    private OsMediaDelivery() {}
    public enum State { MISSING, RECEIVING, VERIFYING, REJECTED, INSTALLED }
    private static final java.util.concurrent.ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean busy = new AtomicBoolean();
    private static volatile long rejectedStamp = -1;
    private static volatile boolean copying;

    private static boolean eligible(Context app) {
        return !OsPlatform.LOCAL && OsPlatform.owner(app) && app.getSystemService(UserManager.class).isUserUnlocked();
    }

    public static State state(Context app) {
        try {
            if (!eligible(app)) return State.MISSING;
            if (new MediaPack(app).installed()) return State.INSTALLED;
            if (copying) return State.VERIFYING;
            var source = MediaInbox.path(app);
            if (!source.isFile() || source.length() == 0) return State.MISSING;
            if (source.length() < MediaPack.SIZE) return State.RECEIVING;
            if (source.length() != MediaPack.SIZE || source.lastModified() == rejectedStamp) return State.REJECTED;
            return State.VERIFYING;
        } catch (Exception unavailable) { return State.MISSING; }
    }

    public static void checkInbox(Context context) {
        Context app = context.getApplicationContext();
        if (!eligible(app) || !busy.compareAndSet(false, true)) return;
        IO.execute(() -> {
            long stamp = -1;
            try {
                var pack = new MediaPack(app);
                if (pack.installed()) return;
                var source = MediaInbox.reserve(app);
                if (source.length() != MediaPack.SIZE) return;
                stamp = source.lastModified();
                if (stamp == rejectedStamp || !eligible(app)) return;
                copying = true;
                pack.install(app);
            } catch (Exception rejected) { rejectedStamp = stamp; }
            finally { copying = false; busy.set(false); }
        });
    }
}
