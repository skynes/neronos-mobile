package net.skynes.neronos.system;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.pm.LauncherApps;
import android.os.RemoteException;
import android.os.UserManager;
import net.skynes.neronos.bridge.IShortcutGrant;
import net.skynes.neronos.bridge.ShortcutIndex;

final class ShortcutBroker {
    private ShortcutBroker() {}

    private static boolean ready(Context context) {
        var users = context.getSystemService(UserManager.class);
        var lock = context.getSystemService(KeyguardManager.class);
        return users != null && users.isSystemUser() && users.isUserForeground() && users.isUserUnlocked()
                && lock != null && !lock.isKeyguardLocked() && NeronSystemService.isRomPair(context);
    }

    static String[] list(Context context, String query, int offset) {
        if (!ready(context)) return null;
        var page = ShortcutIndex.list(context.getSystemService(LauncherApps.class), query, offset, true);
        return ready(context) ? page : null;
    }

    static boolean start(Context context, String token, IShortcutGrant grant) {
        if (grant == null || !ready(context)) return false;
        return ShortcutIndex.start(context.getSystemService(LauncherApps.class), token, true, () -> {
            try { return grant.consume() && ready(context); }
            catch (RemoteException disconnected) { return false; }
        });
    }
}
