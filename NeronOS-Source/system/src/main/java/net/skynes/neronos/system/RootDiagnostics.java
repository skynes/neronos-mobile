package net.skynes.neronos.system;

import android.content.Context;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;
import net.skynes.neronos.bridge.RootPolicy;
import net.skynes.neronos.bridge.RootPolicy.Decision;
import java.io.IOException;

final class RootDiagnostics {
    static final String STORE = "phone_authority";
    static final String APP_LIFECYCLE = "app_lifecycle";
    private static final String SOCKET = "neron_rootdiag";

    static boolean supported(Context context) {
        return "userdebug".equals(Build.TYPE) && "husky".equals(Build.DEVICE)
                && NeronSystemService.canRename(context)
                && new java.io.File("/dev/socket/" + SOCKET).exists();
    }



    static boolean authoritySettingsSupported(Context context) {
        var users = context.getSystemService(android.os.UserManager.class);
        var lock = context.getSystemService(android.app.KeyguardManager.class);
        return "userdebug".equals(Build.TYPE) && "husky".equals(Build.DEVICE)
                && NeronSystemService.isRomPair(context) && users != null && users.isSystemUser() && users.isUserUnlocked()
                && lock != null && !lock.isKeyguardLocked()
                && context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    static boolean appLifecycleAllowed(Context context) {
        var prefs = context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
        return authoritySettingsSupported(context) && net.skynes.neronos.bridge.AppLifecyclePolicy.automatic(
                prefs.getString("level", "Standard"), true, prefs.getBoolean(APP_LIFECYCLE, false));
    }

    static Decision decision(Context context, String program) {
        if (RootPolicy.opcode(program) == 0 || !supported(context)) return Decision.DENY;
        var prefs = context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
        var risk = RootPolicy.risk(program);
        if (risk == RootPolicy.Risk.REVERSIBLE && !NeronSystemService.canChangePowerSave(context)) return Decision.DENY;
        if (risk == RootPolicy.Risk.CRITICAL && context.checkSelfPermission(android.Manifest.permission.REBOOT)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) return Decision.DENY;
        return RootPolicy.decideProgram(prefs.getString("level", "Standard"), program,
                prefs.getBoolean(program, false));
    }

    static boolean run(Context context, String program, int timeout, boolean confirmed) {
        if (timeout < 100 || timeout > 5000 || RootPolicy.opcode(program) == 0) return false;
        boolean success = false;
        try (LocalSocket socket = new LocalSocket()) {
            socket.connect(new LocalSocketAddress(SOCKET, LocalSocketAddress.Namespace.RESERVED));
            socket.setSoTimeout(Math.min(timeout, 500));
            if (socket.getPeerCredentials().getUid() != 0) return false;
            Decision current = decision(context, program);
            if (current == Decision.DENY || current == Decision.ASK && !confirmed) return false;
            int opcode = RootPolicy.opcode(program);
            socket.getOutputStream().write(opcode == 1 ? 1 : 2);
            if (socket.getInputStream().read() != (opcode == 1 ? '0' : 'E')) return false;
            current = decision(context, program);
            if (current == Decision.DENY || current == Decision.ASK && !confirmed) return false;
            success = switch (opcode) {
                case 1, 2 -> true;
                case 3, 4 -> setSaver(context, opcode == 3);
                case 5 -> {
                    Log.i("NeronRoot", "root_reboot authorized=" + current + "; requesting normal reboot");
                    context.getSystemService(PowerManager.class).reboot(null);
                    yield false;
                }
                default -> false;
            };
            return success;
        } catch (IOException | ReflectiveOperationException | RuntimeException unavailable) {
            return false;
        } finally {
            Log.i("NeronRoot", program + " confirmed=" + confirmed + " success=" + success);
        }
    }

    private static boolean setSaver(Context context, boolean enabled) throws ReflectiveOperationException {
        PowerManager power = context.getSystemService(PowerManager.class);
        if (power == null) return false;
        if (power.isPowerSaveMode() == enabled) return true;
        var setter = PowerManager.class.getMethod("setPowerSaveModeEnabled", boolean.class);
        return Boolean.TRUE.equals(setter.invoke(power, enabled)) && power.isPowerSaveMode() == enabled;
    }
}

