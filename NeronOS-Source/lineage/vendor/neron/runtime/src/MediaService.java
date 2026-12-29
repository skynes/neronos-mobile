package net.skynes.neronos.runtime;

import android.app.Service;
import android.content.Intent;
import android.content.pm.*;
import android.os.*;

/** Only the preinstalled personal client can request a challenge. Its UID is not a grant. */
public final class MediaService extends Service {
    private static final String CLIENT = "net.skynes.neronos";
    private static final String SYSTEM = CLIENT + ".system";
    private static final String PERMISSION = SYSTEM + ".permission.BIND_NERON";
    private MediaBroker broker;

    private boolean allowed(int uid) {
        if (uid < 10000 || uid >= 100000 || !getSystemService(UserManager.class).isSystemUser()
                || checkCallingPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED) return false;
        return trustedClient(getPackageManager(),uid);
    }

    static boolean trustedClient(PackageManager pm, int uid) {
        try {
            String[] names = pm.getPackagesForUid(uid);
            var client = pm.getPackageInfo(CLIENT,0);
            var permission = pm.getPermissionInfo(PERMISSION,0);
            return names != null && names.length == 1 && CLIENT.equals(names[0]) && client.sharedUserId == null
                && client.applicationInfo.uid == uid && (client.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                && (pm.getApplicationInfo(SYSTEM,0).flags & ApplicationInfo.FLAG_SYSTEM) != 0
                && SYSTEM.equals(permission.packageName) && permission.getProtection() == PermissionInfo.PROTECTION_SIGNATURE
                && permission.getProtectionFlags() == 0 && pm.checkSignatures(CLIENT,SYSTEM) == PackageManager.SIGNATURE_MATCH;
        } catch (PackageManager.NameNotFoundException unavailable) { return false; }
    }

    // Provision through the reviewed ROM input only. No TOFU, extras, properties or debug keys.
    private static final String ISSUER = "";
    static boolean provisioned() { return !ISSUER.isEmpty(); }
    static final MediaAdmission.Enrollment grants = new MediaAdmission.Enrollment(
            SystemClock::elapsedRealtime,BrokerIdentity::epoch);

    @Override public IBinder onBind(Intent ignored) {
        if (!provisioned() || !AvfBoot.permitted(this)) return null;
        MediaLease leases;
        try {
            leases = new MediaLease(grants,SystemClock::elapsedRealtime,BrokerIdentity::epoch,
                    BrokerIdentity.publicHex(BrokerIdentity.load()),ISSUER);
        } catch (Exception unavailable) { return null; }
        broker = new MediaBroker(this::allowed,grants,leases,
                (live,request,uid,proof,kernel,image,ready) ->
                        AvfBoot.runMedia(this,live,request,uid,proof,kernel,image,ready));
        return broker;
    }
    @Override public boolean onUnbind(Intent ignored) { shutdown(); return false; }
    @Override public void onDestroy() { shutdown(); super.onDestroy(); }
    private void shutdown() {
        if (broker != null) broker.close();
        broker = null;
        grants.revoke();
    }
}
