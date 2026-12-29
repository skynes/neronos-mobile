package net.skynes.neronos.system;

import android.app.usage.NetworkStatsManager;
import android.content.Context;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import net.skynes.neronos.bridge.ISimGrant;
import org.json.JSONObject;

final class SimTraffic {
    private static String status(String state) {
        return JSONObject.wrap(java.util.Map.of("status", state)).toString();
    }

    static String run(Context app, int target, String action, long value, long end, ISimGrant grant) {
        synchronized (SimProvisionJob.class) {
            try {
                if (grant == null || !grant.active() || target <= 0) return status("blocked");
                var users = app.getSystemService(android.os.UserManager.class);
                if (!users.isSystemUser() || !users.isUserUnlocked() || users.hasUserRestriction(android.os.UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS)
                        || "roaming".equals(action) && users.hasUserRestriction(android.os.UserManager.DISALLOW_DATA_ROAMING)) return status("blocked");
                if (SimProvisionJob.busy() || SimOperationActivity.inReview()) return status("busy");
                var subscriptions = app.getSystemService(SubscriptionManager.class);
                if (!subscriptions.isActiveSubscriptionId(target)) return status("inactive_subscription");
                var phone = app.getSystemService(TelephonyManager.class).createForSubscriptionId(target);
                var result = new JSONObject().put("subscription_id", target).put("status", "ok");
                if ("roaming".equals(action)) {
                    if (value != 0 && value != 1) return status("blocked");
                    if (app.checkSelfPermission("android.permission.MODIFY_PHONE_STATE") != 0) return status("roaming_unavailable");
                    var setter = TelephonyManager.class.getMethod("setDataRoamingEnabled", boolean.class);
                    var getter = TelephonyManager.class.getMethod("isDataRoamingEnabled");
                    if (!grant.active() || !subscriptions.isActiveSubscriptionId(target)) return status("blocked");
                    setter.invoke(phone, value == 1);
                    boolean actual = (boolean) getter.invoke(phone);
                    if (actual != (value == 1)) return status("unverified");
                    return result.put("enabled", actual).toString();
                }
                if ("usage".equals(action)) {
                    String subscriber = phone.getSubscriberId();
                    if (subscriber == null || subscriber.isBlank()) return status("subscriber_unavailable");
                    if (value <= 0 || end <= value || end > System.currentTimeMillis()) return status("invalid_interval");
                    var bucket = app.getSystemService(NetworkStatsManager.class).querySummaryForDevice(
                            android.net.ConnectivityManager.TYPE_MOBILE, subscriber, value, end);
                    if (bucket == null) return status("usage_unavailable");
                    return result.put("start_ms", value).put("end_ms", end).put("rx_bytes", bucket.getRxBytes())
                            .put("tx_bytes", bucket.getTxBytes()).put("total_bytes", Math.addExact(bucket.getRxBytes(), bucket.getTxBytes())).toString();
                }
                if (!"limit".equals(action) && !"warning".equals(action) || value != -1 && (value <= 0 || value > 9007199254740991L)) return status("blocked");
                return NetworkThreshold.change(app, target, action, value, grant);
            } catch (SecurityException denied) { return status("permission_denied"); }
            catch (Exception unavailable) { return status("unverified"); }
        }
    }
}
