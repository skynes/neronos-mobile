package com.f2p.neron.classes.device;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import net.skynes.neronos.McpJournal;
import android.content.Intent;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.StatFs;

import androidx.lifecycle.MutableLiveData;
import com.f2p.neron.R;
import com.google.gson.JsonObject;
import net.skynes.neronos.WorkerApprovalActivity;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import java.io.IOException;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

public final class OsWorkerService extends Service {
    static final String CHANNEL = "local_os_reads";
    private static final int ID = 12408;
    private static final int REVIEW = ID + 1;
    private static volatile OsWorkerSession current;
    static final MutableLiveData<Boolean> enabled = new MutableLiveData<>(false);
    private final Handler main = new Handler(Looper.getMainLooper());
    private OsWorkerSession running;
    private static OsWorkerService instance;
    private boolean waiting;

    static JsonObject offerDiagnostics(Context app, String ticket) {
        var worker = current;
        return worker == null ? null : DiagnosticsActivity.offer(app, worker, ticket);
    }

    static String videoUrl(Context app, String session) {
        var worker = current;
        if (worker == null) return null;
        var gateway = new PhoneGateway(app, worker, null, () -> worker == current && visible(app));
        return worker.peer.videoUrl(session, gateway.testMediaGrant(), worker.linked.binding());
    }

    static boolean visible(Context context) {
        if (!RemoteAccess.enabled(context)) return false;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        NotificationChannel channel = manager.getNotificationChannel(CHANNEL);
        return manager.areNotificationsEnabled() && (channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE);
    }

    static boolean remembered(Context context, OsRegistration.State linked) {
        return OsPlatform.LOCAL && linked != null && linked.linked() && linked.binding().equals(
                context.getSharedPreferences(CHANNEL, MODE_PRIVATE).getString("boot_binding", null));
    }

    static void remember(Context context, OsRegistration.State linked, boolean allow) {
        if (!OsPlatform.LOCAL) return;
        if (allow && (current == null || !current.linked.equals(linked) || !visible(context))) return;
        context.getSharedPreferences(CHANNEL, MODE_PRIVATE).edit()
                .putString("boot_binding", allow ? linked.binding() : null).commit();
    }

    static void restore(Context context, OsRegistration.State linked) {
        if (remembered(context, linked) && current == null) start(context, linked);
    }

    static boolean start(Context context, OsRegistration.State linked) {
        if (!OsPlatform.owner(context) || !visible(context) || current != null) return false;
        current = new OsWorkerSession(linked);
        try {
            context.startForegroundService(new Intent(context, OsWorkerService.class));
            enabled.setValue(true);
            return true;
        } catch (RuntimeException denied) {
            clear();
            return false;
        }
    }

    private static void clear() {
        if (current != null) { current.media.close(); current.peer.stop(); }
        HandsService.reset();
        current = null;
        enabled.setValue(false);
    }

    static void stop(Context context) {
        dismiss(context);
        remember(context, null, false);
        if (current == null) return;
        clear();
        context.stopService(new Intent(context, OsWorkerService.class));
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (current == null || intent == null || "stop".equals(intent.getAction())) {
            if (!OsPlatform.LOCAL && intent != null && "stop".equals(intent.getAction())) RemoteAccess.setEnabled(this, false);
            dismiss(this);
            remember(this, null, false);
            clear();
            stopSelf();
            return START_NOT_STICKY;
        }
        running = current;
        instance = this;
        try {
            NotificationManager manager = getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.os_worker_title),
                    NotificationManager.IMPORTANCE_LOW));
            if (!visible(this)) throw new IllegalStateException();
            startForeground(ID, notification(false));
            poll(running);
        } catch (RuntimeException denied) {
            clear();
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    static void refreshMode(Context context) {
        if (current != null) {
            current.revokeMedia();
            current.peer.rotate();
        }
        HandsService.reset();
        if (instance != null && current != null && visible(context)) {
            context.getSystemService(NotificationManager.class).notify(ID, instance.notification(instance.waiting));
        }
    }

    private Notification notification(boolean waiting) {
        PendingIntent stop = PendingIntent.getService(this, ID, new Intent(this, OsWorkerService.class)
                .setAction("stop"), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(getString(R.string.os_worker_title))
                .setContentText(getString(waiting ? R.string.os_worker_wait : switch (RemoteAccess.level(this)) {
                    case ASK -> R.string.os_worker_reads;
                    case BASIC, STANDARD -> R.string.remote_media_active;
                    case EXTENDED -> R.string.remote_full_active;
                    case FULL -> R.string.remote_hands_full_active;
                }))
                .setOnlyAlertOnce(true).setOngoing(true).setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .addAction(new Notification.Action.Builder(null, getString(R.string.os_worker_stop), stop).build()).build();
    }

    private static void dismiss(Context context) {
        if (current != null) current.offered.set(null);
        context.getSystemService(NotificationManager.class).cancel(REVIEW);
    }

    public static String review(String id) {
        if (LanReview.matches(id)) return LanReview.review(id);
        var step = current == null ? null : current.offered.get();
        return current != null && step != null && step.id().equals(id) && step.live() && !OsRegistration.MEDIA.equals(step.capability())
                ? step.capability() + ":" + step.direction() : null;
    }

    static OsRegistration.Proposal mediaReview(String id) {
        var session = current;
        var step = session == null ? null : session.offered.get();
        return step != null && step.id().equals(id) && step.live() && OsRegistration.MEDIA.equals(step.capability())
                && "offline".equals(step.direction()) ? step : null;
    }

    static void acceptMedia(MediaApprovalActivity owner) {
        var step = owner.takeAuthenticated();
        var session = current;
        if (step == null || session == null || !session.offered.compareAndSet(step, null)) return;
        var app = owner.getApplicationContext();
        app.getSystemService(NotificationManager.class).cancel(REVIEW);
        try {
            var launch = new OsMediaLaunch(app, session.media.begin(step.id()), () -> session == current && visible(app),
                    phase -> report(app, session, step, phase));
            OsPlatform.WORKER.execute(() -> launch.start(session.linked, step));
        } catch (SecurityException busy) { report(app, session, step, "denied"); }
    }

    public static void decline(Context context, String id) {
        if (LanReview.matches(id)) { LanReview.decline(context, id); return; }
        var session = current;
        var step = session == null ? null : session.offered.get();
        if (step == null || !step.id().equals(id) || !session.offered.compareAndSet(step, null)) return;
        context.getSystemService(NotificationManager.class).cancel(REVIEW);
        report(context.getApplicationContext(), session, step, "denied");
    }

    private static void report(Context app, OsWorkerSession session, OsRegistration.Proposal step, String phase) {
        OsPlatform.WORKER.execute(() -> {
            if (session != current) return;
            try {
                OsPlatform.client(app, () -> session == current && visible(app)).finish(session.linked, step, phase);
            } catch (IOException unavailable) {
                return;
            }
        });
    }

    public interface Completion {
        void finish(String phase);
    }

    public static void decide(Context context, String id, BooleanSupplier focused, Consumer<Completion> result) {
        if (LanReview.matches(id)) {
            result.accept(focused.getAsBoolean() ? LanReview.claim(context, id) : null);
            return;
        }
        var session = current;
        var step = session == null ? null : session.offered.get();
        if (step == null || OsRegistration.MEDIA.equals(step.capability()) || !step.id().equals(id)
                || !session.offered.compareAndSet(step, null)) {
            result.accept(null);
            return;
        }
        Context app = context.getApplicationContext();
        app.getSystemService(NotificationManager.class).cancel(REVIEW);
        if (!step.live() || !focused.getAsBoolean()) { result.accept(null); return; }
        OsPlatform.WORKER.execute(() -> {
            try {
                OsPlatform.client(app, () -> session == current && visible(app)).claim(session.linked, step);
                app.getMainExecutor().execute(() -> {
                    if (session != current || !step.live() || !visible(app) || !focused.getAsBoolean()) {
                        report(app, session, step, "denied");
                        result.accept(null);
                        return;
                    }
                    var sent = new java.util.concurrent.atomic.AtomicBoolean();
                    result.accept(phase -> {
                        if (sent.compareAndSet(false, true)) report(app, session, step, phase);
                    });
                });
            } catch (IOException denied) {
                app.getMainExecutor().execute(() -> result.accept(null));
            }
        });
    }

    private synchronized boolean present(OsWorkerSession session, OsRegistration.Proposal step) throws IOException {
        OsPlatform.requireReady(this, () -> session == current && visible(this));
        boolean media = OsRegistration.MEDIA.equals(step.capability());
        if (media && (!"offline".equals(step.direction()) || !OsMediaLaunch.available(this))) return false;
        var offered = session.offered;
        if (!offered.compareAndSet(null, step)) return false;
        Intent intent = new Intent(this, media ? MediaApprovalActivity.class : WorkerApprovalActivity.class).setAction(step.id());
        PendingIntent tap = PendingIntent.getActivity(this, REVIEW, intent,
                PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE);
        long remaining = java.time.Duration.between(java.time.Instant.now(), step.expires()).toMillis();
        if (remaining <= 0 || current != session) { offered.compareAndSet(step, null); return false; }
        String label = getString(media ? R.string.os_media_title : WorkerApprovalActivity.label(step.capability() + ":" + step.direction()));
        var notification = new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(getString(R.string.os_worker_title)).setContentText(getString(R.string.os_worker_review, label))
                .setVisibility(Notification.VISIBILITY_SECRET).setContentIntent(tap).setTimeoutAfter(remaining)
                .setAutoCancel(true).build();
        getSystemService(NotificationManager.class).notify(REVIEW, notification);
        main.postDelayed(() -> offered.compareAndSet(step, null), remaining);
        return true;
    }

    static String catalogRevision(Context context) {
        var session = current;
        return session == null || OsPlatform.LOCAL ? null : session.peer.revision(context);
    }

    private void poll(OsWorkerSession session) {
        if (session != current) return;
        OsPlatform.WORKER.execute(() -> {
            if (session != current) return;
            OsRegistration client = OsPlatform.client(this, () -> session == current && visible(this));
            var keyguard = getSystemService(android.app.KeyguardManager.class);
            boolean locked = !OsPlatform.LOCAL && keyguard != null && keyguard.isKeyguardLocked();
            if (!locked) OsMediaDelivery.checkInbox(this);
            int delay = locked ? session.locked(client) : session.next(client, new OsRegistration.Reader() {
                private String grant;
                private String capability;
                @Override public McpJournal beginCall(String capability, String agentSession, String chatTag) {
                    var trace = session.chats.forCall(agentSession, chatTag, null, session.legacyCalls);
                    return new McpJournal(OsWorkerService.this, McpJournal.Source.WORKER,
                            OsRegistration.MEDIA.equals(capability) ? "nos_media_offline_request"
                                    : "nos_" + capability.replace('.', '_'), null, trace, chatTag);
                }
                @Override public boolean automatic(String action) {
                    capability = action;
                    grant = RemoteAccess.grant(OsWorkerService.this, action);
                    return stillAllowed();
                }
                private boolean stillAllowed() {
                    return grant != null && session == current && grant.equals(RemoteAccess.grant(OsWorkerService.this, capability));
                }
                @Override public void execute(OsRegistration.Proposal step) throws IOException {
                    if (!stillAllowed() || !step.live()) return;
                    client.claim(session.linked, step);
                    OsPlatform.requireReady(OsWorkerService.this, () -> stillAllowed() && visible(OsWorkerService.this));
                    String phase = RemoteSettings.apply(OsWorkerService.this, step, () -> stillAllowed() && step.live());
                    client.finish(session.linked, step, phase);
                }
                @Override public JsonObject inspect(String capability, String selection) throws IOException {
                    OsPlatform.requireReady(OsWorkerService.this, () -> session == current && visible(OsWorkerService.this));
                    if (capability.startsWith("mcp.")) {
                        var rpc = new PhoneGateway(OsWorkerService.this, session, this,
                                () -> session == current && visible(OsWorkerService.this));
                        return rpc.worker(capability, selection);
                    }
                    if (capability.startsWith("hands.")) return HandsService.execute(OsWorkerService.this, capability, selection,
                            () -> session == current && visible(OsWorkerService.this));
                    return RemoteInspection.read(OsWorkerService.this, capability, selection);
                }
                @Override public JsonObject read(String capability) throws IOException {
                    OsPlatform.requireReady(OsWorkerService.this, () -> session == current && visible(OsWorkerService.this));
                    return OsWorkerService.read(OsWorkerService.this, capability);
                }
                @Override public boolean present(OsRegistration.Proposal step) throws IOException {
                    return OsWorkerService.this.present(session, step);
                }
                @Override public void cancel(String request) {
                    if (session == current) session.media.stop(request);
                    var step = session.offered.get();
                    if (session == current && step != null && step.id().equals(request)
                            && session.offered.compareAndSet(step, null)) {
                        getSystemService(NotificationManager.class).cancel(REVIEW);
                    }
                }
            });
            main.post(() -> {
                if (session != current) return;
                if (delay < 0 || !visible(this)) { stop(this); return; }
                boolean deferred = delay >= 1000 && !(locked && session.backgroundAllowed(this));
                if (waiting != deferred) {
                    waiting = deferred;
                    getSystemService(NotificationManager.class).notify(ID, notification(waiting));
                }
                main.postDelayed(() -> poll(session), delay);
            });
        });
    }

    static JsonObject read(Context context, String capability) throws IOException {
        JsonObject data = new JsonObject();
        switch (capability) {
            case "device.battery" -> {
                BatteryManager battery = context.getSystemService(BatteryManager.class);
                int level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                if (level < 0 || level > 100) throw new IOException();
                data.addProperty("level_percent", level);
                data.addProperty("charging", battery.isCharging());
            }
            case "device.storage" -> {
                StatFs storage = new StatFs(context.getFilesDir().getPath());
                data.addProperty("available_bytes", storage.getAvailableBytes());
                data.addProperty("total_bytes", storage.getTotalBytes());
            }
            case "device.time" -> {
                ZonedDateTime now = ZonedDateTime.now();
                data.addProperty("time", now.format(DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)));
                data.addProperty("utc_offset_minutes", now.getOffset().getTotalSeconds() / 60);
            }
            case "device.date" -> data.addProperty("date", java.time.LocalDate.now().toString());
            default -> throw new IOException();
        }
        return data;
    }

    @Override public void onDestroy() {
        if (instance == this) instance = null;
        if (running == current) { dismiss(this); clear(); }
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
