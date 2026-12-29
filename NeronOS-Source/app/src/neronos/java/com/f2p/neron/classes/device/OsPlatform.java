package com.f2p.neron.classes.device;

import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.IBinder;
import android.os.UserManager;
import android.provider.Settings;
import android.util.AtomicFile;
import com.f2p.neron.BuildConfig;

import net.skynes.neronos.bridge.BridgePolicy;
import net.skynes.neronos.bridge.IOsEnrollment;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.CookieHandler;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import javax.net.ssl.HttpsURLConnection;

/** Only installed in the NeronOS flavor. Never register a sideloaded APK or a secondary user. */
final class OsPlatform {
    static final boolean LOCAL = BuildConfig.DEBUG && BuildConfig.LOCAL_OS_WORKER;
    static String origin() { return LOCAL ? "https://neronos.test" : com.f2p.neron.classes.Config.origin(); }
    static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final ComponentName TARGET = new ComponentName(BridgePolicy.SYSTEM, BridgePolicy.ENROLLMENT);
    private static final Set<String> ROUTES = Set.of("challenge", "register", "status", "start", "poll", "bind", "logout", "updates/challenge");

    static boolean inRom(Context context) {
        return (context.getApplicationInfo().flags & ApplicationInfo.FLAG_SYSTEM) != 0;
    }

    static boolean owner(Context context) {
        UserManager users = context.getSystemService(UserManager.class);
        return inRom(context) && users != null && users.isSystemUser();
    }

    enum Requirement { OWNER, SETUP, UNLOCK, INTERNET, SERVICE }

    static final class Deferred extends IOException {
        final Requirement requirement;
        Deferred(Requirement requirement) { this.requirement = requirement; }
    }

    static OsRegistration client(Context context) { return client(context, () -> true); }

    static OsRegistration client(Context context, BooleanSupplier active) {
        Context app = context.getApplicationContext();
        return new OsRegistration(new Cache(app), operation -> sign(app, operation, active), (route, body) -> {
            if (route.equals("worker/presence")) requirePresence(app, active);
            else requireReady(app, active);
            if (route.equals("updates/challenge")) {
                if (LOCAL || !BuildConfig.NERON_SEALED_UPDATES) throw new IOException();
                return post(app, OsUpdates.GLOBAL, route, body);
            }
            return post(app, origin(), route, body);
        });
    }

    static void requireReady(Context app, BooleanSupplier active) throws IOException {
        requireReady(app, active, false);
    }

    static void requirePresence(Context app, BooleanSupplier active) throws IOException {
        requireReady(app, active, true);
    }

    static void requireNetwork(Context app, BooleanSupplier active, boolean allowLocked) throws IOException {
        if (!active.getAsBoolean()) throw new IOException();
        if (!owner(app)) throw new Deferred(Requirement.OWNER);
        UserManager users = app.getSystemService(UserManager.class);
        KeyguardManager lock = app.getSystemService(KeyguardManager.class);
        if (!users.isUserUnlocked() || lock == null || (!allowLocked && lock.isKeyguardLocked())) {
            throw new Deferred(Requirement.UNLOCK);
        }
        if (Settings.Global.getInt(app.getContentResolver(), Settings.Global.DEVICE_PROVISIONED, 0) != 1
                || Settings.Secure.getInt(app.getContentResolver(), "user_setup_complete", 0) != 1) {
            throw new Deferred(Requirement.SETUP);
        }
        ConnectivityManager network = app.getSystemService(ConnectivityManager.class);
        NetworkCapabilities caps = network == null ? null : network.getNetworkCapabilities(network.getActiveNetwork());
        if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
            throw new Deferred(Requirement.INTERNET);
        }
    }

    private static void requireReady(Context app, BooleanSupplier active, boolean presenceOnly) throws IOException {
        requireNetwork(app, active, presenceOnly);
        PackageManager pm = app.getPackageManager();
        try {
            ServiceInfo service = pm.getServiceInfo(TARGET, 0);
            if (service.exported && service.enabled && BridgePolicy.PERMISSION.equals(service.permission)
                    && (service.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                    && pm.checkSignatures(app.getPackageName(), BridgePolicy.SYSTEM) == PackageManager.SIGNATURE_MATCH
                    && pm.checkPermission("android.permission.READ_PRIVILEGED_PHONE_STATE", BridgePolicy.SYSTEM)
                            == PackageManager.PERMISSION_GRANTED) return;
        } catch (PackageManager.NameNotFoundException | SecurityException unavailable) { /* no trusted service */ }
        throw new Deferred(Requirement.SERVICE);
    }

    private static byte[] sign(Context app, OsRegistration.Proof operation, BooleanSupplier active) throws Exception {
        requireReady(app, active);
        class Connection implements ServiceConnection {
            final CountDownLatch connected = new CountDownLatch(1);
            volatile IOsEnrollment remote;
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                if (TARGET.equals(name)) remote = IOsEnrollment.Stub.asInterface(binder);
                connected.countDown();
            }
            @Override public void onNullBinding(ComponentName name) { onServiceDisconnected(name); }
            @Override public void onBindingDied(ComponentName name) { onServiceDisconnected(name); }
            @Override public void onServiceDisconnected(ComponentName name) {
                remote = null;
                connected.countDown();
            }
        }
        Connection connection = new Connection();
        try {
            if (!app.bindService(new Intent().setComponent(TARGET), connection, Context.BIND_AUTO_CREATE)
                    || !connection.connected.await(5, TimeUnit.SECONDS)) throw new IOException();
            IOsEnrollment api = connection.remote;
            requireReady(app, active);
            if (api == null || api.getProtocol() != IOsEnrollment.PROTOCOL) throw new Deferred(Requirement.SERVICE);
            return operation.sign(api);
        } finally {
            try { app.unbindService(connection); } catch (IllegalArgumentException ignored) {}
        }
    }

    private static DeviceSession.Response post(Context context, String base, String route, byte[] body) throws IOException {
        boolean worker = Set.of("worker", "worker/result", "worker/claim", "worker/finish", "worker/presence", "worker/diagnostics",
                "worker/media/prepare", "worker/media/issue").contains(route);
        if (LOCAL && route.startsWith("worker/media/")) throw new IOException();
        if ((!worker && !ROUTES.contains(route)) || CookieHandler.getDefault() != null) throw new IOException();
        URL endpoint = new URL(base + "/api/neron/v1/device/os/" + route);
        var connection = (HttpsURLConnection) endpoint.openConnection();
        try {
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(12000);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Cache-Control", "no-store");
            if (route.equals("worker")) {
                connection.setRequestProperty("X-Neron-OS-Inspect", "1");
                connection.setRequestProperty("X-Neron-OS-Agent-Session", "2");
                if (OsMediaLaunch.available(context)) connection.setRequestProperty("X-Neron-OS-Media", "offline-v1");
                String revision = OsWorkerService.catalogRevision(context);
                if (revision != null) connection.setRequestProperty("X-Neron-OS-Catalog", revision);
            }
            if (route.equals("worker") || route.equals("worker/result") && body.length > 4096) {
                connection.setRequestProperty("X-Neron-OS-Hands", "1");
            }
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);
            try (var output = connection.getOutputStream()) { output.write(body); }
            int status = connection.getResponseCode();
            String type = connection.getContentType();
            if (type == null || !type.split(";", 2)[0].trim().equalsIgnoreCase("application/json")) {
                throw new IOException();
            }
            try (var input = status == 200 ? connection.getInputStream() : connection.getErrorStream()) {
                if (input == null) throw new IOException();
                byte[] bytes = input.readNBytes(4097);
                if (bytes.length > 4096) throw new IOException();
                return new DeviceSession.Response(status, new String(bytes, StandardCharsets.UTF_8));
            }
        } finally {
            connection.disconnect();
        }
    }

    private static final class Cache implements OsRegistration.Store {
        private final AtomicFile file;
        Cache(Context context) {
            file = new AtomicFile(new File(context.getNoBackupFilesDir(),
                    LOCAL ? "neronos-local-v1.json" : "neronos-registration-v1.json"));
        }
        @Override public String read() throws IOException {
            if (!file.getBaseFile().exists()) return null;
            try (var input = file.openRead()) {
                byte[] bytes = input.readNBytes(4097);
                if (bytes.length > 4096) throw new IOException();
                return new String(bytes, StandardCharsets.UTF_8);
            }
        }
        @Override public void write(String json) throws IOException {
            FileOutputStream output = file.startWrite();
            try {
                output.write(json.getBytes(StandardCharsets.UTF_8));
                file.finishWrite(output);
            } catch (IOException error) {
                file.failWrite(output);
                throw error;
            }
            if (!json.equals(read())) throw new IOException();
        }
    }
}
