package net.skynes.neronos.bridge;

import net.skynes.neronos.bridge.NeronOperation;
import net.skynes.neronos.bridge.NeronResult;
import android.os.ParcelFileDescriptor;
import android.app.PendingIntent;
import net.skynes.neronos.bridge.IShortcutGrant;
import net.skynes.neronos.bridge.ISimGrant;
import net.skynes.neronos.bridge.IOwnUpdateGrant;

// v2 is a separate binder descriptor so v1 clients remain usable with a v2 service.
interface INeronSystemV2 {
    const int PROTOCOL = 2;
    int getProtocol();
    int getStatusFlags();
    NeronResult requestOperation(in NeronOperation request);
    NeronResult getOperation(String requestId);
    NeronResult cancelOperation(String requestId);
    NeronResult requestRename(String requestId, String name);
    String readAmbient();
    NeronResult requestAmbient(String requestId, String change);
    boolean rootAvailable(String program);
    NeronResult requestRootDiagnostic(String requestId, String program, int timeoutMs);
    boolean automaticApkInstall();
    boolean automaticAppLifecycle();
    boolean installExternalApk(in ParcelFileDescriptor apk, String packageName, String sha256, in PendingIntent result, boolean automatic);
    int getPhoneVmCapabilities();
    String readSimStatus();
    String[] readShortcuts(String query, int offset);
    boolean startShortcut(String token, IShortcutGrant grant);
    String readBatteryUsage(int hours, int endHoursAgo, int offset);
    String provisionEsim(String scope, String requestId, String code, String nickname, boolean roaming, ISimGrant grant);
    String esimProgress(String scope, String requestId);
    String changeEsim(String scope, String requestId, String action, int subscriptionId, ISimGrant grant);
    String simTraffic(int subscriptionId, String action, long value, long end, ISimGrant grant);
    String readWifi();
    String connectWifi(String ssid, String password, ISimGrant grant);
    String[] readPowerGestures();
    NeronResult requestPowerGesture(String requestId, String change);
    boolean inferenceWindow(IBinder owner, boolean acquire);
    boolean ownUpdateAllowed();
    boolean installOwnUpdate(in ParcelFileDescriptor apk, in byte[] manifest, in PendingIntent result, IOwnUpdateGrant grant);
}
