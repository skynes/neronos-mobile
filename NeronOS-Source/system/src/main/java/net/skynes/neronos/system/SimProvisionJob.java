package net.skynes.neronos.system;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.UserManager;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import android.telephony.euicc.DownloadableSubscription;
import android.telephony.euicc.EuiccManager;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.skynes.neronos.bridge.ISimGrant;
import net.skynes.neronos.bridge.SimChange;
import net.skynes.neronos.bridge.SimPolicy;
import net.skynes.neronos.bridge.SimProvision;
import net.skynes.neronos.bridge.SimProvision.Profile;
import net.skynes.neronos.bridge.SimProvision.Stop;
import org.json.JSONObject;

final class SimProvisionJob implements SimProvision.Device {
    private static SimProvisionJob running;
    private static SimChange pending;
    private final Context app;
    private final SubscriptionManager subscriptions;
    private final EuiccManager euicc;
    private final ISimGrant grant;
    private final String key, nickname;
    private final boolean roaming;
    private final SimProvision flow = new SimProvision(this);
    private String code;

    private SimProvisionJob(Context app, String key, String code, String nickname, boolean roaming, ISimGrant grant) {
        this.app = app;
        this.key = key;
        this.code = code;
        this.nickname = nickname;
        this.roaming = roaming;
        this.grant = grant;
        subscriptions = app.getSystemService(SubscriptionManager.class);
        euicc = app.getSystemService(EuiccManager.class);
    }

    private static String editReadiness(Context app) {
        var users = app.getSystemService(UserManager.class);
        if (!users.isSystemUser() || !users.isUserUnlocked() || users.hasUserRestriction(UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS)) return "blocked";
        var euicc = app.getSystemService(EuiccManager.class);
        if (euicc == null || !euicc.isEnabled() || !SimOperationActivity.canEdit(app)) return "esim_unavailable";
        return "ready";
    }

    static String preflight(Context app) {
        String state = editReadiness(app);
        if (!"ready".equals(state)) return state;
        if (app.getSystemService(UserManager.class).hasUserRestriction(UserManager.DISALLOW_DATA_ROAMING)) return "blocked";
        if (!SimOperationActivity.canSelect(app)) return "data_switch_unavailable";
        try {
            TelephonyManager.class.getMethod("setDataRoamingEnabled", boolean.class);
            TelephonyManager.class.getMethod("isDataRoamingEnabled");
            return "ready";
        } catch (ReflectiveOperationException | SecurityException denied) { return "roaming_unavailable"; }
    }

    static synchronized boolean busy() { return running != null; }

    private static String result(String status, SimProvision flow) {
        try {
            var result = new JSONObject().put("status", status);
            if (flow != null) {
                result.put("step", flow.step);
                if (flow.subscriptionId > 0) result.put("subscription_id", flow.subscriptionId);
            }
            return result.toString();
        } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
    }

    static synchronized String progress(Context app, String scope, String id) {
        if (!SimProvision.validRequest(scope, id)) return result("blocked", null);
        String key = scope + ":" + id;
        if (running != null && running.key.equals(key)) return result("running", running.flow);
        return app.getSharedPreferences("sim_jobs", 0).getString(key, result("unknown", null));
    }

    static synchronized String start(Context app, String scope, String id, String code, String nickname, boolean roaming, ISimGrant grant) {
        if (!SimProvision.validRequest(scope, id) || !SimPolicy.validCode(code) || !SimPolicy.validNickname(nickname)
                || grant == null) return result("blocked", null);
        var prefs = app.getSharedPreferences("sim_jobs", 0);
        String key = scope + ":" + id;
        if (prefs.contains(key)) return progress(app, scope, id);
        if (busy() || SimOperationActivity.inReview()) return result("busy", null);
        String readiness = preflight(app);
        if (!"ready".equals(readiness)) return result(readiness, null);
        String marker;
        try {
            marker = android.util.Base64.encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest(code.getBytes(StandardCharsets.UTF_8)), android.util.Base64.NO_WRAP);
        } catch (java.security.NoSuchAlgorithmException unavailable) { return result("blocked", null); }
        if (prefs.contains(marker)) return result("already_submitted", null);
        if (!prefs.edit().putBoolean(marker, true).putString(key, result("unknown", null)).commit()) return result("blocked", null);
        var job = new SimProvisionJob(app, key, code, nickname, roaming, grant);
        return launch(job, null);
    }

    private static String launch(SimProvisionJob job, SimChange change) {
        pending = null;
        running = job;
        new Thread(() -> {
            String status = change == null ? job.flow.run(job.nickname, job.roaming) : job.execute(change);
            synchronized (SimProvisionJob.class) {
                running = null;
                job.app.getSharedPreferences("sim_jobs", 0).edit().putString(job.key, result(status, job.flow)).commit();
            }
        }, "esim-provision").start();
        return result("running", job.flow);
    }

    static synchronized String change(Context app, String scope, String id, String action, int target, ISimGrant grant) {
        boolean prepare = id == null;
        if (prepare) id = UUID.randomUUID().toString();
        if (!SimProvision.validRequest(scope, id) || grant == null || !("disable".equals(action) || "delete".equals(action))) {
            return result("blocked", null);
        }
        String key = scope + ":" + id;
        var prefs = app.getSharedPreferences("sim_jobs", 0);
        if (!prepare && prefs.contains(key)) return progress(app, scope, id);
        if (busy() || SimOperationActivity.inReview()) return result("busy", null);
        if (!"ready".equals(editReadiness(app))) return result("blocked", null);
        var job = new SimProvisionJob(app, key, null, null, false, grant);
        var current = job.target(target);
        if (current == null || !current.eligible(action)) return result("blocked", null);
        long now = android.os.SystemClock.elapsedRealtime();
        if (prepare) {
            pending = new SimChange(scope, id, action, current, now + 60000);
            try {
                return new JSONObject().put("status", "prepared").put("request_id", id).put("action", action)
                        .put("subscription_id", target).put("expires_in_seconds", 60).toString();
            } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
        }
        var change = pending;
        if (change == null || !change.accepts(scope, id, action, target, now) || !current.equals(change.target())) return result("blocked", null);
        if (!prefs.edit().putString(key, result("unknown", null)).commit()) return result("blocked", null);
        job.flow.subscriptionId = target;
        job.flow.step = action;
        return launch(job, change);
    }

    private SimChange.Target target(int id) {
        for (var info : subscriptions.getAllSubscriptionInfoList()) {
            if (info.getSubscriptionId() != id || !info.isEmbedded()) continue;
            if (info.isOpportunistic()) throw new IllegalStateException();
            boolean active = subscriptions.isActiveSubscriptionId(id);
            if (active) {
                var live = subscriptions.getActiveSubscriptionInfo(id);
                if (live == null || live.getPortIndex() != info.getPortIndex() || live.getCardId() != info.getCardId()
                        || !info.getIccId().equals(live.getIccId()) || live.getSimSlotIndex() != info.getSimSlotIndex()) throw new IllegalStateException();
            }
            return new SimChange.Target(id, info.getCardId(), info.getIccId(), info.getSimSlotIndex(), info.getPortIndex(), active,
                    id == SubscriptionManager.getDefaultDataSubscriptionId() || id == SubscriptionManager.getActiveDataSubscriptionId());
        }
        return null;
    }

    private String execute(SimChange change) {
        try {
            var expected = change.target();
            var manager = euicc.createForCardId(expected.card());
            if (!manager.isEnabled()) return "blocked";
            submit(callback -> {
                if (!grant.active() || !"ready".equals(editReadiness(app)) || !expected.equals(target(expected.id()))
                        || android.os.SystemClock.elapsedRealtime() >= change.expires()) throw new Stop("blocked");
                if (change.action().equals("delete")) manager.deleteSubscription(expected.id(), callback);
                else manager.switchToSubscription(SubscriptionManager.INVALID_SUBSCRIPTION_ID, expected.port(), callback);
            });
            for (int attempt = 0; attempt < 30; attempt++) {
                if (!manager.isEnabled() || !SimOperationActivity.canEdit(app)) return "unverified";
                var current = target(expected.id());
                boolean present = profiles().stream().anyMatch(item -> !item.usable() || expected.iccid().equals(item.iccid()) || item.id() == expected.id());
                if (change.observed(current, present)) return change.action().equals("delete") ? "deletion_observed" : "disable_observed";
                pause();
            }
            return "unverified";
        } catch (Stop stopped) { return stopped.status; }
        catch (Exception failed) { return "unknown"; }
    }

    @Override public boolean authorized() {
        try { return grant.active() && "ready".equals(preflight(app)); }
        catch (android.os.RemoteException | RuntimeException denied) { return false; }
    }

    @Override public List<Profile> profiles() {
        var profiles = new ArrayList<Profile>();
        for (var info : subscriptions.getAllSubscriptionInfoList()) {
            if (!info.isEmbedded()) continue;
            if (info.isOpportunistic()) throw new IllegalStateException();
            profiles.add(new Profile(info.getSubscriptionId(), info.getCardId(), info.getIccId(),
                    info.getSimSlotIndex() >= 0, String.valueOf(info.getDisplayName())));
        }
        return profiles;
    }

    @Override public boolean selected(int id) {
        return SimPolicy.selected(id, SubscriptionManager.getDefaultDataSubscriptionId(), SubscriptionManager.getActiveDataSubscriptionId());
    }

    private TelephonyManager phone(int id) { return app.getSystemService(TelephonyManager.class).createForSubscriptionId(id); }

    @Override public boolean roaming(int id) {
        try { return (boolean) TelephonyManager.class.getMethod("isDataRoamingEnabled").invoke(phone(id)); }
        catch (ReflectiveOperationException unavailable) { throw new IllegalStateException(unavailable); }
    }

    @Override public void pause() throws InterruptedException { Thread.sleep(1000); }

    @Override public void apply(String step, Profile target) throws Exception {
        if (!authorized()) throw new Stop("blocked");
        if (target != null && profiles().stream().noneMatch(item -> target.matches(item)
                && item.active() == (step.equals("data") || step.equals("roaming")))) throw new Stop("profile_changed");
        if (step.equals("data")) {
            if (!selected(target.id())) SubscriptionManager.class.getMethod("setDefaultDataSubId", int.class).invoke(subscriptions, target.id());
            return;
        }
        if (step.equals("roaming")) {
            if (!selected(target.id())) throw new Stop("profile_changed");
            TelephonyManager.class.getMethod("setDataRoamingEnabled", boolean.class).invoke(phone(target.id()), roaming);
            return;
        }
        submit(callback -> {
            switch (step) {
                case "download" -> {
                    var subscription = DownloadableSubscription.forActivationCode(code);
                    code = null;
                    euicc.downloadSubscription(subscription, false, callback);
                }
                case "rename" -> euicc.createForCardId(target.card()).updateSubscriptionNickname(target.id(), nickname, callback);
                case "enable" -> euicc.createForCardId(target.card()).switchToSubscription(target.id(), callback);
                default -> throw new Stop("blocked");
            }
        });
    }

    private interface Submission { void send(PendingIntent callback) throws Exception; }

    private void submit(Submission operation) throws Exception {
        String action = app.getPackageName() + ".esim." + UUID.randomUUID();
        var response = new CompletableFuture<Integer>();
        var receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) { response.complete(getResultCode()); }
        };
        var callback = PendingIntent.getBroadcast(app, 0, new Intent(action).setPackage(app.getPackageName()),
                PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE);
        app.registerReceiver(receiver, new IntentFilter(action), Context.RECEIVER_NOT_EXPORTED);
        try {
            operation.send(callback);
            int result = response.get(150, TimeUnit.SECONDS);
            if (result == EuiccManager.EMBEDDED_SUBSCRIPTION_RESULT_RESOLVABLE_ERROR) throw new Stop("user_action_required");
            if (result != EuiccManager.EMBEDDED_SUBSCRIPTION_RESULT_OK) throw new Stop("failed");
        } finally {
            callback.cancel();
            app.unregisterReceiver(receiver);
        }
    }
}
