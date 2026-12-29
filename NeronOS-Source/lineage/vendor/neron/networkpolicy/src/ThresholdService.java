package net.skynes.neronos.networkpolicy;

import android.app.KeyguardManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.NetworkPolicy;
import android.net.NetworkPolicyManager;
import android.net.NetworkTemplate;
import android.os.Binder;
import android.os.IBinder;
import android.os.UserManager;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import java.util.Arrays;
import java.util.HexFormat;
import net.skynes.neronos.bridge.INetworkThreshold;
import net.skynes.neronos.bridge.ISimGrant;
import org.json.JSONObject;

public final class ThresholdService extends Service {
    private static final String SYSTEM = "net.skynes.neronos.system";
    private static final String SIGNER = "@SIGNER@";

    private boolean trusted(int uid) throws PackageManager.NameNotFoundException {
        var packages = getPackageManager();
        var info = packages.getApplicationInfo(SYSTEM, 0);
        return uid >= 10000 && uid < 100000 && info.uid == uid && info.enabled && info.isSystemApp()
                && info.isPrivilegedApp() && Arrays.equals(packages.getPackagesForUid(uid), new String[]{SYSTEM})
                && packages.hasSigningCertificate(SYSTEM, HexFormat.of().parseHex(SIGNER), PackageManager.CERT_INPUT_SHA256);
    }

    private boolean available() {
        var users = getSystemService(UserManager.class);
        return users.isSystemUser() && users.isUserUnlocked() && !getSystemService(KeyguardManager.class).isDeviceLocked()
                && !users.hasUserRestriction(UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS);
    }

    private static NetworkPolicy select(NetworkPolicy[] policies, String subscriber) {
        NetworkPolicy found = null;
        for (var policy : policies) {
            int rule = policy.template.getMatchRule();
            if (rule != NetworkTemplate.MATCH_CARRIER && rule != NetworkTemplate.MATCH_MOBILE) continue;
            var ids = policy.template.getSubscriberIds();
            if (!ids.contains(subscriber)) continue;
            if (found != null || ids.size() != 1) return null;
            found = policy;
        }
        return found;
    }

    private static String status(String state) {
        return JSONObject.wrap(java.util.Map.of("status", state)).toString();
    }

    private synchronized String update(int uid, int target, String action, long value, ISimGrant grant) throws Exception {
        if (!trusted(uid) || target <= 0 || !Threshold.valid(action, value) || grant == null
                || !available() || !grant.active()) return status("blocked");
        var subscriptions = getSystemService(SubscriptionManager.class);
        if (!subscriptions.isActiveSubscriptionId(target)) return status("inactive_subscription");
        var phone = getSystemService(TelephonyManager.class).createForSubscriptionId(target);
        String subscriber = phone.getSubscriberId();
        if (subscriber == null || subscriber.isBlank()) return status("subscriber_unavailable");
        var manager = getSystemService(NetworkPolicyManager.class);
        var policies = manager.getNetworkPolicies();
        var selected = select(policies, subscriber);
        if (selected == null) return status("no_unique_policy");
        var next = Threshold.change(action, value, selected.limitBytes, selected.warningBytes);
        if (next == null) return status("threshold_conflict");
        if (!grant.active() || !available() || !subscriptions.isActiveSubscriptionId(target)
                || !subscriber.equals(phone.getSubscriberId()) || !Arrays.equals(policies, manager.getNetworkPolicies()))
            return status("policy_changed");
        selected.limitBytes = next.limit();
        selected.warningBytes = next.warning();
        if ("limit".equals(action)) selected.lastLimitSnooze = -1;
        else selected.lastWarningSnooze = -1;
        selected.inferred = false;
        manager.setNetworkPolicies(policies);
        var observed = select(manager.getNetworkPolicies(), subscriber);
        if (!selected.equals(observed) || !subscriptions.isActiveSubscriptionId(target)
                || !subscriber.equals(phone.getSubscriberId())) return status("unverified");
        return new JSONObject().put("status", "ok").put("subscription_id", target)
                .put("limit_bytes", next.limit()).put("warning_bytes", next.warning()).toString();
    }

    private final INetworkThreshold.Stub endpoint = new INetworkThreshold.Stub() {
        @Override public String change(int target, String action, long value, ISimGrant grant) {
            int uid = Binder.getCallingUid();
            long token = Binder.clearCallingIdentity();
            try { return update(uid, target, action, value, grant); }
            catch (SecurityException denied) { return status("permission_denied"); }
            catch (Exception failure) { return status("unverified"); }
            finally { Binder.restoreCallingIdentity(token); }
        }
    };

    @Override public IBinder onBind(Intent intent) { return endpoint; }
}
