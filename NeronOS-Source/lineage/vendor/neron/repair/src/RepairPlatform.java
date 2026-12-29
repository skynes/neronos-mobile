package net.skynes.neronos.repair;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Environment;
import android.os.PowerManager;
import android.os.SystemProperties;
import android.os.UserManager;
import android.os.image.DynamicSystemManager;
import android.os.storage.StorageManager;
import android.provider.Settings;
import com.android.internal.widget.LockPatternUtils;

final class RepairPlatform implements RepairController.Platform {
    private final Context context;
    private final DynamicSystemManager dsu;
    private static final String[] PERSONAL = {"net.skynes.neronos", "net.skynes.neronos.system"};

    RepairPlatform(Context context) {
        this.context = context.getApplicationContext();
        dsu = (DynamicSystemManager) context.getSystemService(Context.DYNAMIC_SYSTEM_SERVICE);
    }

    public boolean running() { return dsu.isInUse(); }
    public boolean installed() { return dsu.isInstalled(); }
    public boolean enabled() { return dsu.isEnabled(); }
    public boolean ours() { return RepairController.SLOT.equals(dsu.getActiveDsuSlot()); }
    public boolean repairCredential() {
        return new LockPatternUtils(context).isSecure(LockPatternUtils.USER_REPAIR_MODE);
    }

    boolean labEnabled() { return context.getResources().getBoolean(R.bool.lab_entry); }

    public boolean ownerReady() {
        UserManager users = context.getSystemService(UserManager.class);
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        return labEnabled()
                && users.isSystemUser() && users.isAdminUser() && users.isUserUnlocked()
                && keyguard.isDeviceSecure() && !keyguard.isDeviceLocked()
                && LockPatternUtils.isRepairModeSupported(context)
                && !LockPatternUtils.isRepairModeActive(context)
                && SystemProperties.get("os.aot.path").isEmpty()
                && context.getSystemService(StorageManager.class).getStorageVolumes().stream()
                        .noneMatch(volume -> volume.isRemovable())
                && Settings.Global.getInt(context.getContentResolver(), Settings.Global.ADB_ENABLED, 1) == 0
                && Settings.Global.getInt(context.getContentResolver(), "adb_wifi_enabled", 0) == 0
                && Environment.getDataDirectory().getUsableSpace() >= RepairController.SIZE + (4L << 30);
    }

    boolean prepareGuest() {
        if (!labEnabled() || !running() || !ours() || !repairCredential()
                || !context.getSystemService(UserManager.class).isSystemUser()) return false;
        if (!Settings.Global.putInt(context.getContentResolver(), Settings.Global.REPAIR_MODE_ACTIVE, 1)) return false;
        PackageManager packages = context.getPackageManager();
        for (String name : PERSONAL) {
            if (packages.getApplicationEnabledSetting(name) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
                packages.setApplicationEnabledSetting(name, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, 0);
            }
        }
        return true;
    }

    public boolean guestActive() {
        return labEnabled() && context.getSystemService(UserManager.class).isSystemUser()
                && LockPatternUtils.isRepairModeActive(context);
    }

    public boolean begin() { return dsu.startInstallation(RepairController.SLOT); }
    public boolean allocate() {
        return dsu.createPartition("userdata", RepairController.SIZE, false).second != null;
    }
    public boolean close() { return dsu.closePartition(); }
    public boolean finish() { return dsu.finishInstallation(); }
    public void abort() { dsu.abort(); }
    public boolean enable() { return dsu.setEnable(true, false); }
    public boolean remove() { return dsu.remove(); }
    public void reboot() { context.getSystemService(PowerManager.class).reboot(null); }
}
