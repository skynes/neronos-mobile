package net.skynes.neronos.lanmcp;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;
import com.f2p.neron.R;
import com.f2p.neron.classes.device.RemoteAccess;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import javax.net.ssl.X509TrustManager;

public final class TrustedPc implements X509TrustManager {
    private final Context context;
    static final long DAY = 86400000L;
    static final long SILENCE = 45000L;
    record Request(String key, RemoteAccess.Level level) {}
    private static Request pending;
    private static long lastContact;
    private static final android.os.Handler timer = new android.os.Handler(android.os.Looper.getMainLooper());
    private static final Runnable checkContact = TrustedPc::expire;
    private static long next;
    static final androidx.lifecycle.MutableLiveData<Boolean> changed = new androidx.lifecycle.MutableLiveData<>(false);
    TrustedPc(Context context) { this.context = context; }

    private static android.content.SharedPreferences store(Context context) {
        return context.getSharedPreferences("adb_trust_v1", Context.MODE_PRIVATE);
    }

    private static boolean available(Context context) {
        String state = LanService.state.getValue();
        var lock = context.getSystemService(KeyguardManager.class);
        return state != null && state.startsWith("adb:") && LanService.mode == R.id.lan_adb
                && RemoteAccess.enabled(context) && !lock.isDeviceLocked() && !lock.isKeyguardLocked()
                && context.getSystemService(android.os.PowerManager.class).isInteractive();
    }

    static synchronized Request current(Context context) {
        if (pending != null && (SystemClock.elapsedRealtime() - lastContact >= SILENCE || !available(context)
                || pending.level != RemoteAccess.level(context))) cancel();
        return pending;
    }

    private static synchronized void expire() {
        if (pending == null) return;
        long remaining = SILENCE - (SystemClock.elapsedRealtime() - lastContact);
        if (remaining <= 0) cancel();
        else timer.postDelayed(checkContact, remaining);
    }

    static synchronized void cancel(Request request) {
        if (request != null && request == pending) cancel();
    }

    static synchronized void cancel() {
        timer.removeCallbacks(checkContact);
        pending = null;
        changed.postValue(false);
    }

    public static synchronized String query(Context context, String action, String key) {
        if (!key.matches("[0-9a-f]{64}") || !available(context)) return "unavailable";
        if (remaining(context, key) > 0) {
            String value = LanService.state.getValue();
            if (value == null || !value.startsWith("adb:")) return "unavailable";
            String[] parts = value.split("\n");
            return parts[0] + ":" + parts[1];
        }
        long now = SystemClock.elapsedRealtime();
        if (current(context) == null && action.equals("adb-request") && now >= next) {
            next = now + 10000;
            pending = new Request(key, RemoteAccess.level(context));
            lastContact = now;
            timer.postDelayed(checkContact, SILENCE);
            changed.postValue(true);
        }
        if (pending == null || !pending.key.equals(key)) return "denied";
        if (action.equals("adb-cancel")) { cancel(); return "denied"; }
        if (action.equals("adb-status")) lastContact = now;
        return "pending";
    }

    private static int boot(Context context) {
        return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
    }

    static synchronized boolean approve(Context context, Request request, int days, boolean authenticated) {
        if (request == null || request != current(context) || days != 1 && days != 7 || boot(context) < 0) return false;
        if (!authenticated && context.getSystemService(KeyguardManager.class).isDeviceSecure()) return false;
        long now = SystemClock.elapsedRealtime();
        String scope = (java.util.UUID.randomUUID().toString() + java.util.UUID.randomUUID()).replace("-", "");
        boolean saved = store(context).edit().putString(request.key, boot(context) + ":" + request.level + ":" + now + ":" + (now + DAY * days) + ":" + scope).commit();
        if (!saved) store(context).edit().remove(request.key).apply();
        cancel();
        return saved;
    }

    static long remaining(Context context, String key) {
        String[] grant = store(context).getString(key, "").split(":");
        if (grant.length != 5 || !grant[0].equals(String.valueOf(boot(context))) || !grant[1].equals(RemoteAccess.level(context).name())) return 0;
        long now = SystemClock.elapsedRealtime();
        try { return now < Long.parseLong(grant[2]) ? 0 : Math.max(0, Long.parseLong(grant[3]) - now); }
        catch (NumberFormatException invalid) { return 0; }
    }

    static synchronized String scope(Context context, String key) {
        return remaining(context, key) > 0 && available(context) ? store(context).getString(key, "").split(":")[4] : null;
    }

    static java.util.List<String> list(Context context) {
        return store(context).getAll().keySet().stream().filter(key -> remaining(context, key) > 0).toList();
    }

    public static synchronized void revoke(Context context, String key) {
        var editor = store(context).edit();
        if (key == null) editor.clear(); else editor.remove(key);
        editor.commit();
        cancel();
    }

    static String fingerprint(java.security.cert.Certificate cert) throws CertificateException {
        try {
            var hex = new StringBuilder();
            for (byte part : MessageDigest.getInstance("SHA-256").digest(cert.getEncoded())) hex.append(String.format(java.util.Locale.ROOT, "%02x", part));
            return hex.toString();
        } catch (java.security.GeneralSecurityException failure) { throw new CertificateException(failure); }
    }

    @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    @Override public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException { throw new CertificateException(); }
    @Override public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException {
        if (chain == null || chain.length != 1 || scope(context, fingerprint(chain[0])) == null) throw new CertificateException();
        chain[0].checkValidity();
    }
}
