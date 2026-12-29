package com.android.server.wm;

import static android.hardware.display.DisplayManager.*;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.ImageReader;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Parcel;
import android.os.PowerManager;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.os.UserHandle;
import android.os.UserManager;
import android.view.Display;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;
import com.android.internal.os.BackgroundThread;

public final class NeronRecipeDisplay extends Binder implements IBinder.DeathRecipient {
    private static final String CLIENT = "net.skynes.neronos";
    private static final String ACTION = CLIENT + ".RECIPE_DISPLAY_V2";
    private static final int OPEN = FIRST_CALL_TRANSACTION, WINDOW = OPEN + 1, CLOSE = OPEN + 2;
    private static final int PROBE = OPEN + 3, PARK = OPEN + 4, TAKE = OPEN + 5;
    private static final int EXISTING_TASK = -2, PROTECTED = -3, CHANGED = -4, OBSCURED = -5, BUSY = -6;
    private static final Handler TIMER = BackgroundThread.getHandler();
    private static volatile NeronRecipeDisplay active;
    private final Context context;
    private final WindowManagerService wm;
    private final IBinder owner;
    private final int caller;
    private final long issued = SystemClock.elapsedRealtime();
    private final Binder cookie = new Binder();
    private final Runnable timeout = this::close;
    private String target, revision;
    private int uid, displayId;
    private VirtualDisplay display;
    private PowerManager.WakeLock power;
    private ImageReader sink;
    private Task task;
    private volatile boolean closed;
    private boolean started;
    private boolean singleTask;
    private volatile long parkedUntil;
    private IBinder parkedWindow;
    private IBinder verifiedWindow;

    public static void install(Context context, WindowManagerService wm, String signer) {
        if (wm == null) return;
        context.registerReceiverAsUser(new BroadcastReceiver() {
            @Override public void onReceive(Context ignored, Intent intent) {
                int sender = getSentFromUid();
                try {
                    var pm = context.getPackageManager();
                    var info = pm.getApplicationInfo(CLIENT, 0);
                    var packages = pm.getPackagesForUid(sender);
                    if (sender != info.uid || packages == null || packages.length != 1
                            || !CLIENT.equals(getSentFromPackage()) || !info.isSystemApp()
                            || !pm.hasSigningCertificate(CLIENT, java.util.HexFormat.of().parseHex(signer),
                                    PackageManager.CERT_INPUT_SHA256)) return;
                    IBinder owner = intent.getExtras().getBinder("owner");
                    if (owner == null) return;
                    Parcel data = Parcel.obtain();
                    try {
                        data.writeStrongBinder(new NeronRecipeDisplay(context, wm, owner, sender));
                        owner.transact(OPEN, data, null, FLAG_ONEWAY);
                    } finally { data.recycle(); }
                } catch (PackageManager.NameNotFoundException | RuntimeException | RemoteException unavailable) { return; }
            }
        }, UserHandle.SYSTEM, new IntentFilter(ACTION), CLIENT + ".system.permission.BIND_NERON",
                TIMER, Context.RECEIVER_EXPORTED);
    }

    private NeronRecipeDisplay(Context context, WindowManagerService wm, IBinder owner, int caller) {
        this.context = context;
        this.wm = wm;
        this.owner = owner;
        this.caller = caller;
    }

    @Override protected synchronized boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
        if (getCallingUid() != caller || reply == null || closed) return false;
        long identity = clearCallingIdentity();
        int result = -1;
        try {
            if ((code == OPEN || code == PROBE) && display == null && SystemClock.elapsedRealtime() - issued < 2500) {
                target = data.readString();
                uid = data.readInt();
                revision = data.readString();
                data.enforceNoDataAvail();
                result = prepare();
                if (result == 1 && code == OPEN) result = open();
            } else if (display != null && live()) {
                if (code == WINDOW && parkedUntil == 0) result = window();
                else if (code == PARK && parkedUntil == 0) result = park(data.readInt());
                else if (code == TAKE && parkedUntil != 0) result = take();
            }
        } catch (Exception unavailable) {
            result = -1;
        } finally {
            try { if (code == CLOSE || code == TAKE || code == PROBE || result < 0) close(); }
            finally { restoreCallingIdentity(identity); }
        }
        reply.writeInt(result);
        return true;
    }

    private boolean live() throws PackageManager.NameNotFoundException {
        if (closed || !owner.isBinderAlive() || SystemClock.elapsedRealtime() >= (parkedUntil == 0 ? issued + 12000 : parkedUntil)
                || ActivityManager.getCurrentUser() != UserHandle.USER_SYSTEM
                || !context.getSystemService(UserManager.class).isUserUnlocked()) return false;
        var info = context.getPackageManager().getPackageInfo(target, 0);
        return uid >= Process.FIRST_APPLICATION_UID && uid <= Process.LAST_APPLICATION_UID && uid != caller
                && info.sharedUserId == null && info.applicationInfo.uid == uid && !info.applicationInfo.isSystemApp()
                && info.applicationInfo.enabled && revision.equals(info.getLongVersionCode() + ":"
                        + info.firstInstallTime + ":" + info.lastUpdateTime);
    }

    private Intent launch;

    private int prepare() throws Exception {
        if (!live()) return -1;
        if (active != null) return BUSY;
        var pm = context.getPackageManager();
        launch = pm.getLaunchIntentForPackage(target);
        if (launch == null || launch.getComponent() == null || !target.equals(launch.getComponent().getPackageName())) return -1;
        var entry = pm.getActivityInfo(launch.getComponent(), 0);
        singleTask = entry.launchMode == ActivityInfo.LAUNCH_SINGLE_TASK;
        if (!entry.enabled || !entry.exported || entry.permission != null || entry.applicationInfo.uid != uid
                || (!singleTask && entry.launchMode != ActivityInfo.LAUNCH_SINGLE_TOP
                && entry.launchMode != ActivityInfo.LAUNCH_MULTIPLE)) return -1;
        synchronized (wm.mGlobalLock) { return conflict() ? EXISTING_TASK : 1; }
    }

    private boolean conflict() {
        return wm.mRoot.getActivity(record -> record.getUid() == uid && (singleTask || record.isVisibleRequested())) != null;
    }

    private int open() throws Exception {
        owner.linkToDeath(this, 0);
        TIMER.postDelayed(timeout, 12000);
        power = context.getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Neron:Recipe");
        power.acquire(12000);
        var metrics = context.getResources().getDisplayMetrics();
        int width = metrics.widthPixels, height = metrics.heightPixels;
        sink = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
        sink.setOnImageAvailableListener(reader -> {
            try (var image = reader.acquireLatestImage()) { }
            catch (IllegalStateException released) { return; }
        }, TIMER);
        display = context.getSystemService(DisplayManager.class).createVirtualDisplay("Neron Recipe", width,
                height, metrics.densityDpi, sink.getSurface(), VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                | VIRTUAL_DISPLAY_FLAG_TRUSTED | VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP
                | VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED | VIRTUAL_DISPLAY_FLAG_OWN_FOCUS
                | VIRTUAL_DISPLAY_FLAG_STEAL_TOP_FOCUS_DISABLED | VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL);
        if (display == null || !live()) return -1;
        displayId = display.getDisplay().getDisplayId();
        if (displayId <= 0 || !reserveDisplay()) return -1;
        var options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId);
        options.setLaunchCookie(cookie);
        launch.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        context.startActivityAsUser(launch, options.toBundle(), UserHandle.SYSTEM);
        synchronized (wm.mGlobalLock) { return started && !closed ? displayId : -1; }
    }

    private boolean reserveDisplay() throws InterruptedException {
        long until = SystemClock.elapsedRealtime() + 500;
        while (!closed && SystemClock.elapsedRealtime() < until) {
            synchronized (wm.mGlobalLock) {
                if (active != null) return false;
                var area = wm.mRoot.getDisplayContent(displayId);
                if (area != null) {
                    if (!isolated(area) || conflict()) return false;
                    active = this;
                    return true;
                }
            }
            Thread.sleep(20);
        }
        return false;
    }

    private boolean isolated(DisplayContent area) {
        return area != null && area.isPrivate() && area.hasOwnFocus() && area.isKeyguardAlwaysUnlocked()
                && !area.canStealTopFocus() && area.getDisplay().isValid()
                && (area.getDisplay().getFlags() & Display.FLAG_TRUSTED) != 0;
    }

    static boolean allows(ActivityRecord next, ActivityRecord source, Task destination,
            TaskDisplayArea preferred, ActivityOptions options) {
        NeronRecipeDisplay lease = active;
        if (lease == null) return true;
        int id = lease.displayId;
        boolean initial = options != null && options.getLaunchCookie() == lease.cookie;
        boolean from = source != null && source.getDisplayId() == id;
        boolean into = preferred != null && preferred.getDisplayId() == id;
        boolean reuse = destination != null && destination.getDisplayId() == id;
        if (!initial && !from && !into && !reuse && next.launchedFromUid != lease.uid
                && (options == null || options.getLaunchDisplayId() != id)) return true;
        boolean allowed = !lease.closed && lease.parkedUntil == 0 && into && next.getUid() == lease.uid && lease.target.equals(next.packageName)
                && (initial ? !lease.started && destination == null && source == null && !lease.conflict()
                        : from && reuse && source.getTask() == destination && next.launchedFromUid == lease.uid);
        if (allowed) lease.started = true;
        else lease.cancel();
        return allowed;
    }

    private int window() {
        IBinder token;
        synchronized (wm.mGlobalLock) {
            var area = wm.mRoot.getDisplayContent(displayId);
            if (active != this || !isolated(area)) return -1;
            var focus = area.mCurrentFocus;
            if (focus == null || !focus.isDrawn()) return task == null ? 0 : -1;
            if (focus.isSecureLocked() || (focus.mAttrs.flags & WindowManager.LayoutParams.FLAG_SECURE) != 0) return PROTECTED;
            if (!focus.isVisible() || focus.mOwnerUid != uid
                    || !target.equals(focus.getOwningPackage()) || focus.mActivityRecord == null
                    || focus.getTask() == null || (task != null && task != focus.getTask())) return CHANGED;
            if (area.getWindow(other -> other != focus && other.isVisible()) != null) return task == null ? 0 : OBSCURED;
            task = focus.getTask();
            if (area.getActivity(record -> record.getUid() != uid || record.getTask() != task) != null) return CHANGED;
            token = focus.getWindowToken();
        }
        int window = context.getSystemService(AccessibilityManager.class).getAccessibilityWindowId(token);
        verifiedWindow = token;
        return window < 0 ? 0 : window + 1;
    }

    private boolean unchanged(DisplayContent area, IBinder token) {
        if (active != this || closed || !isolated(area) || task == null || !task.isRootTask()) return false;
        var focus = area.mCurrentFocus;
        return focus != null && focus.getWindowToken() == token && focus.getTask() == task && focus.mOwnerUid == uid
                && focus.isDrawn() && focus.isVisible() && target.equals(focus.getOwningPackage())
                && !focus.isSecureLocked() && (focus.mAttrs.flags & WindowManager.LayoutParams.FLAG_SECURE) == 0
                && area.getWindow(other -> other != focus && other.isVisible()) == null
                && area.getActivity(record -> record.getUid() != uid || record.getTask() != task) == null;
    }

    private int park(int windowId) {
        if (windowId < 0 || window() != windowId + 1) return CHANGED;
        synchronized (wm.mGlobalLock) {
            var area = wm.mRoot.getDisplayContent(displayId);
            if (!unchanged(area, verifiedWindow)) return CHANGED;
            parkedWindow = verifiedWindow;
            parkedUntil = SystemClock.elapsedRealtime() + 60000;
        }
        TIMER.removeCallbacks(timeout);
        TIMER.postDelayed(timeout, 60000);
        if (power.isHeld()) power.release();
        return 1;
    }

    private int take() {
        var lock = context.getSystemService(android.app.KeyguardManager.class);
        if (lock.isKeyguardLocked() || lock.isDeviceLocked() || !context.getSystemService(PowerManager.class).isInteractive()) return -1;
        synchronized (wm.mGlobalLock) {
            var primary = wm.mRoot.getDisplayContent(Display.DEFAULT_DISPLAY);
            var area = wm.mRoot.getDisplayContent(displayId);
            if (active != this || closed || SystemClock.elapsedRealtime() >= parkedUntil || primary == null
                    || primary.mCurrentFocus == null || primary.mCurrentFocus.mOwnerUid != caller
                    || !primary.mCurrentFocus.isVisible() || !unchanged(area, parkedWindow))
                return CHANGED;
            closed = true;
            wm.mRoot.moveRootTaskToDisplay(task.mTaskId, Display.DEFAULT_DISPLAY, true);
            return task.getDisplayId() == Display.DEFAULT_DISPLAY ? 1 : CHANGED;
        }
    }

    @Override public void binderDied() { cancel(); }

    private void cancel() {
        closed = true;
        TIMER.post(timeout);
    }

    private synchronized void close() {
        closed = true;
        TIMER.removeCallbacks(timeout);
        try { owner.unlinkToDeath(this, 0); } catch (RuntimeException ignored) { }
        try {
            if (display != null) display.release();
        } finally {
            synchronized (wm.mGlobalLock) { if (active == this) active = null; }
            if (sink != null) sink.close();
            if (power != null && power.isHeld()) power.release();
            display = null;
            sink = null;
            power = null;
        }
    }
}
