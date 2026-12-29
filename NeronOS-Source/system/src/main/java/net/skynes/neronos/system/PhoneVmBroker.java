package net.skynes.neronos.system;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.UserManager;
import net.skynes.neronos.bridge.PhoneVmCapabilities;

final class PhoneVmBroker {
    private static final String RUNTIME = "net.skynes.neronos.runtime";
    private PhoneVmBroker() {}

    static int capabilities(Context context) {
        try {
            UserManager users = context.getSystemService(UserManager.class);
            KeyguardManager lock = context.getSystemService(KeyguardManager.class);
            if (users == null || !users.isUserUnlocked() || lock == null || lock.isDeviceLocked()
                    || !context.getPackageManager().hasSystemFeature("android.software.virtualization_framework")) {
                return PhoneVmCapabilities.UNKNOWN;
            }
            Class<?> type = Class.forName("android.system.virtualmachine.VirtualMachineManager");
            Object manager = context.getSystemService(type);
            if (manager == null) return PhoneVmCapabilities.UNKNOWN;
            int modes = (Integer) type.getMethod("getCapabilities").invoke(manager);
            var packages = context.getPackageManager();
            boolean trusted;
            try {
                var info = packages.getApplicationInfo(RUNTIME, 0);
                trusted = users.isSystemUser() && info.enabled && (info.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                        && packages.checkSignatures("android", RUNTIME) == PackageManager.SIGNATURE_MATCH
                        && java.util.Arrays.equals(packages.getPackagesForUid(info.uid), new String[]{RUNTIME});
            } catch (PackageManager.NameNotFoundException missing) {
                return PhoneVmCapabilities.report(true, modes, false, false);
            }
            return PhoneVmCapabilities.report(true, modes,
                    trusted && packages.checkPermission("android.permission.MANAGE_VIRTUAL_MACHINE", RUNTIME) == PackageManager.PERMISSION_GRANTED,
                    trusted && packages.checkPermission("android.permission.USE_CUSTOM_VIRTUAL_MACHINE", RUNTIME) == PackageManager.PERMISSION_GRANTED);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return PhoneVmCapabilities.UNKNOWN;
        }
    }
}
