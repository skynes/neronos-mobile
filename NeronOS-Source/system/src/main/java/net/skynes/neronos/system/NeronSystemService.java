package net.skynes.neronos.system;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.app.KeyguardManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.media.AudioDeviceInfo;
import android.app.NotificationManager;
import android.media.AudioManager;
import android.net.wifi.WifiManager;
import android.os.Binder;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;

import net.skynes.neronos.bridge.BridgePolicy;
import net.skynes.neronos.bridge.BridgeV2;
import net.skynes.neronos.bridge.INeronSystem;
import net.skynes.neronos.bridge.INeronSystemV2;
import net.skynes.neronos.bridge.IShortcutGrant;
import net.skynes.neronos.bridge.PowerGestures;
import net.skynes.neronos.bridge.NeronOperation;
import net.skynes.neronos.bridge.NeronResult;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Typed system bridge. v1 remains available; v2 is selected by a separate bind action. */
public final class NeronSystemService extends Service {
    private static final int MAX_OPERATIONS = 32;
    private static final long OPERATION_TTL_MS = 30_000L;
    private static volatile NeronSystemService instance;
    private final Object operationLock = new Object();
    private final LinkedHashMap<String, OperationRecord> operations = new LinkedHashMap<>();
    private final AtomicInteger promptSequence = new AtomicInteger(1);
    private final InferenceWindow inference = new InferenceWindow();

    private final INeronSystem.Stub api = new INeronSystem.Stub() {
        @Override public int getProtocol() {
            enforceClientUid();
            return INeronSystem.PROTOCOL;
        }

        @Override public int getStatusFlags() {
            enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try {
                return status(NeronSystemService.this);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        @Override public PendingIntent requestWifiConfirmation(boolean enable) {
            enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try {
                if (!BridgePolicy.canRequestWifi(status(NeronSystemService.this))) return null;
                return operationPrompt(null, BridgeV2.OP_WIFI, enable, 0, SystemClock.elapsedRealtime());
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }
    };

    private final INeronSystemV2.Stub apiV2 = new INeronSystemV2.Stub() {
        @Override public boolean inferenceWindow(IBinder owner, boolean acquire) {
            enforceClientUid();
            int pid = Binder.getCallingPid();
            long identity = Binder.clearCallingIdentity();
            try { return inference.change(NeronSystemService.this, owner, pid, acquire); }
            finally { Binder.restoreCallingIdentity(identity); }
        }

        @Override public String readBatteryUsage(int hours, int endHoursAgo, int offset) {
            enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try {
                return BatteryUsage.read(NeronSystemService.this, hours, endHoursAgo, offset);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        @Override public String[] readShortcuts(String query, int offset) {
            enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try {
                return ShortcutBroker.list(NeronSystemService.this, query, offset);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        @Override public boolean startShortcut(String token, IShortcutGrant grant) {
            enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try {
                return ShortcutBroker.start(NeronSystemService.this, token, grant);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        @Override public String provisionEsim(String scope, String id, String code, String nickname, boolean roaming,
                                               net.skynes.neronos.bridge.ISimGrant grant) {
            enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try { return SimProvisionJob.start(getApplicationContext(), scope, id, code, nickname, roaming, grant); }
            finally { Binder.restoreCallingIdentity(identity); }
        }

        @Override public String readWifi() {
            enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try { return WifiStation.read(getApplicationContext()); }
            finally { Binder.restoreCallingIdentity(identity); }
        }

        @Override public String connectWifi(String ssid, String password, net.skynes.neronos.bridge.ISimGrant grant) {
            enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try { return WifiStation.connect(getApplicationContext(), ssid, password, grant); }
            finally { Binder.restoreCallingIdentity(identity); }
        }

        @Override public String simTraffic(int target, String action, long value, long end, net.skynes.neronos.bridge.ISimGrant grant) {
            enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try { return SimTraffic.run(getApplicationContext(), target, action, value, end, grant); }
            finally { Binder.restoreCallingIdentity(identity); }
        }

        @Override public String changeEsim(String scope, String id, String action, int target,
                                           net.skynes.neronos.bridge.ISimGrant grant) {
            enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try { return SimProvisionJob.change(getApplicationContext(), scope, id, action, target, grant); }
            finally { Binder.restoreCallingIdentity(identity); }
        }

        @Override public String esimProgress(String scope, String id) {
            enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try { return SimProvisionJob.progress(getApplicationContext(), scope, id); }
            finally { Binder.restoreCallingIdentity(identity); }
        }

        @Override public String readSimStatus() {
            enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try {
                return SimStatus.read(NeronSystemService.this);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        @Override public int getPhoneVmCapabilities() {
            enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try {
                return PhoneVmBroker.capabilities(NeronSystemService.this);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        @Override public int getProtocol() {
            enforceClientUid();
            return INeronSystemV2.PROTOCOL;
        }

        @Override public int getStatusFlags() {
            enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try {
                return status(NeronSystemService.this);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        @Override public NeronResult requestOperation(NeronOperation request) {
            int uid = enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try {
                return NeronSystemService.this.requestOperation(request, uid, null);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        @Override public boolean ownUpdateAllowed() {
            enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try { return OwnInstaller.allowed(NeronSystemService.this); }
            finally { Binder.restoreCallingIdentity(identity); }
        }

        @Override public boolean installOwnUpdate(android.os.ParcelFileDescriptor apk, byte[] manifest,
                android.app.PendingIntent result, net.skynes.neronos.bridge.IOwnUpdateGrant grant) {
            try (apk) {
                int uid = enforceClientUid();
                if (apk == null || manifest == null || manifest.length > 1024 || grant == null
                        || result == null || !result.isBroadcast() || result.getCreatorUid() != uid) return false;
                long identity = Binder.clearCallingIdentity();
                try { return OwnInstaller.install(NeronSystemService.this, apk, manifest, result, grant); }
                finally { Binder.restoreCallingIdentity(identity); }
            } catch (java.io.IOException unavailable) { return false; }
        }

        @Override public boolean automaticApkInstall() {
            enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try {
                return ExternalInstaller.allowed(NeronSystemService.this, true);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        @Override public boolean installExternalApk(android.os.ParcelFileDescriptor apk, String packageName,
                                                    String sha256, android.app.PendingIntent result, boolean automatic) {
            try (apk) {
                int uid = enforceClientUid();
                if (result == null || !result.isBroadcast() || result.getCreatorUid() != uid) return false;
                long identity = Binder.clearCallingIdentity();
                try {
                    return ExternalInstaller.install(NeronSystemService.this, apk, packageName, sha256, result, automatic);
                } finally {
                    Binder.restoreCallingIdentity(identity);
                }
            } catch (java.io.IOException unavailable) {
                return false;
            }
        }

        @Override public boolean automaticAppLifecycle() {
            enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try { return RootDiagnostics.appLifecycleAllowed(NeronSystemService.this); }
            finally { Binder.restoreCallingIdentity(identity); }
        }

        @Override public boolean rootAvailable(String program) {
            enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try {
                return RootDiagnostics.decision(NeronSystemService.this, program)
                        != net.skynes.neronos.bridge.RootPolicy.Decision.DENY;
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        @Override public NeronResult requestRootDiagnostic(String requestId, String program, int timeoutMs) {
            int uid = enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try {
                return NeronSystemService.this.requestOperation(new NeronOperation(requestId,
                        BridgeV2.OP_ROOT_DIAGNOSTIC, true, timeoutMs), uid, program);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        @Override public String[] readPowerGestures() {
            enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try {
                if (!canRename(NeronSystemService.this)) return null;
                return new String[]{PowerGestures.read(getContentResolver(), 2),
                        PowerGestures.read(getContentResolver(), 3)};
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        @Override public NeronResult requestPowerGesture(String requestId, String change) {
            int uid = enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try {
                return NeronSystemService.this.requestOperation(
                        new NeronOperation(requestId, BridgeV2.OP_POWER_GESTURE, true), uid, change);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        @Override public String readAmbient() {
            enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try {
                return canRename(NeronSystemService.this) ? AmbientSettings.read(NeronSystemService.this) : null;
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        @Override public NeronResult requestAmbient(String requestId, String change) {
            int uid = enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try {
                return NeronSystemService.this.requestOperation(
                        new NeronOperation(requestId, BridgeV2.OP_AMBIENT, true), uid, change);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        @Override public NeronResult requestRename(String requestId, String name) {
            int uid = enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try {
                return NeronSystemService.this.requestOperation(new NeronOperation(requestId, BridgeV2.OP_RENAME, true), uid, name);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        @Override public NeronResult getOperation(String requestId) {
            int uid = enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try {
                return NeronSystemService.this.getOperation(requestId, uid);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        @Override public NeronResult cancelOperation(String requestId) {
            int uid = enforceClientUid();
            long identity = Binder.clearCallingIdentity();
            try {
                return NeronSystemService.this.cancelOperation(requestId, uid);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }
    };

    private static final class OperationRecord {
        final int callerUid;
        final UserHandle user;
        final NeronOperation request;
        final long issuedAt;
        final long expiresAt;
        final PendingIntent confirmation;
        String deviceName;
        int status = BridgeV2.PENDING_CONFIRMATION;
        int detail = BridgeV2.DETAIL_NONE;

        OperationRecord(int callerUid, NeronOperation request, long issuedAt,
                        long expiresAt, PendingIntent confirmation) {
            this.callerUid = callerUid;
            this.user = UserHandle.getUserHandleForUid(callerUid);
            this.request = request;
            this.issuedAt = issuedAt;
            this.expiresAt = expiresAt;
            this.confirmation = confirmation;
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
    }

    @Override public void onDestroy() {
        inference.close();
        if (instance == this) instance = null;
        synchronized (operationLock) {
            for (OperationRecord record : operations.values()) record.confirmation.cancel();
            operations.clear();
        }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return intent != null && BridgeV2.ACTION_BIND.equals(intent.getAction()) ? apiV2 : api;
    }

    private int enforceClientUid() { return enforceClient(this); }

    static int enforceClient(Context context) {
        context.enforceCallingPermission(BridgePolicy.PERMISSION, "Missing Neron client permission");
        int uid = Binder.getCallingUid();
        PackageManager pm = context.getPackageManager();
        try {
            int expected = pm.getPackageUid(BridgePolicy.CLIENT, 0);
            if (BridgePolicy.trustedCaller(uid, expected, pm.getPackagesForUid(uid),
                    pm.checkSignatures(BridgePolicy.CLIENT, context.getPackageName())
                            == PackageManager.SIGNATURE_MATCH)) return uid;
        } catch (PackageManager.NameNotFoundException ignored) {
            // A client missing in the current Android user is never trusted.
        }
        throw new SecurityException("Untrusted Neron caller");
    }

    private NeronResult requestOperation(NeronOperation request, int callerUid, String name) {
        String requestId = request == null ? "" : request.requestId();
        if (request == null || !BridgePolicy.validRequestId(requestId)) {
            return result(requestId, 0, BridgeV2.DENIED, BridgeV2.DETAIL_INVALID_REQUEST, null, 0);
        }
        boolean rename = request.operation() == BridgeV2.OP_RENAME;
        boolean ambient = request.operation() == BridgeV2.OP_AMBIENT;
        boolean powerGesture = request.operation() == BridgeV2.OP_POWER_GESTURE;
        boolean secureChange = rename || ambient || powerGesture;
        boolean diagnostic = request.operation() == BridgeV2.OP_ROOT_DIAGNOSTIC;
        if (diagnostic ? net.skynes.neronos.bridge.RootPolicy.opcode(name) == 0
                || request.value() < 100 || request.value() > 5000
                : powerGesture ? !PowerGestures.valid(name)
                : ambient ? !AmbientSettings.valid(name) : rename ? !BridgePolicy.validDeviceName(name)
                : !BridgePolicy.validV2Operation(request.operation())) {
            return result(requestId, request.operation(), BridgeV2.UNSUPPORTED,
                    BridgeV2.DETAIL_INVALID_REQUEST, null, status(this));
        }
        synchronized (operationLock) {
            OperationRecord existing = operations.get(requestId);
            if (existing != null) {
                if (existing.callerUid != callerUid || !sameRequest(existing.request, request)
                        || !java.util.Objects.equals(name, existing.deviceName)) {
                    return result(requestId, request.operation(), BridgeV2.REPLAYED,
                            BridgeV2.DETAIL_REVOKED, null, status(this));
                }
                return reconcile(existing);
            }
            int flags = status(this);
            boolean desired = request.enable();
            long now = SystemClock.elapsedRealtime();
            if (!diagnostic && !secureChange && !supportedOperation(flags, request.operation())) {
                return result(requestId, request.operation(), BridgeV2.UNSUPPORTED,
                        BridgeV2.DETAIL_INVALID_REQUEST, null, flags);
            }
            if (!diagnostic && !secureChange && matchesCurrent(request)) {
                return result(requestId, request.operation(), BridgeV2.DONE,
                        BridgeV2.DETAIL_NONE, null, flags);
            }
            if (!diagnostic && (secureChange ? !canRename(this) : !canChangeOperation(request.operation()))) {
                return result(requestId, request.operation(), BridgeV2.DENIED,
                        BridgeV2.DETAIL_NOT_ALLOWED, null, flags);
            }
            var decision = diagnostic ? RootDiagnostics.decision(this, name) : null;
            if (diagnostic) android.util.Log.i("NeronRoot", name + " decision=" + decision);
            if (decision == net.skynes.neronos.bridge.RootPolicy.Decision.DENY) {
                return result(requestId, request.operation(), BridgeV2.DENIED, BridgeV2.DETAIL_NOT_ALLOWED, null, flags);
            }
            PendingIntent prompt = operationPrompt(requestId, request.operation(), desired, request.value(), now, name);
            if (prompt == null) {
                return result(requestId, request.operation(), BridgeV2.FAILED,
                        BridgeV2.DETAIL_NOT_ALLOWED, null, flags);
            }
            OperationRecord record = new OperationRecord(callerUid, request, now,
                    now + OPERATION_TTL_MS, prompt);
            record.deviceName = name;
            operations.put(requestId, record);
            trimOperations();
            if (decision == net.skynes.neronos.bridge.RootPolicy.Decision.AUTO) {
                prompt.cancel();
                record.status = RootDiagnostics.run(this, name, request.value(), false) ? BridgeV2.DONE : BridgeV2.FAILED;
            }
            return reconcile(record);
        }
    }

    private NeronResult getOperation(String requestId, int callerUid) {
        if (!BridgePolicy.validRequestId(requestId)) {
            return result(requestId, 0, BridgeV2.DENIED, BridgeV2.DETAIL_INVALID_REQUEST, null, status(this));
        }
        synchronized (operationLock) {
            OperationRecord record = operations.get(requestId);
            if (record == null || record.callerUid != callerUid
                    || !record.user.equals(UserHandle.getUserHandleForUid(callerUid))) {
                return result(requestId, 0, BridgeV2.DENIED, BridgeV2.DETAIL_NOT_OWNER, null, status(this));
            }
            return reconcile(record);
        }
    }

    private NeronResult cancelOperation(String requestId, int callerUid) {
        if (!BridgePolicy.validRequestId(requestId)) {
            return result(requestId, 0, BridgeV2.DENIED, BridgeV2.DETAIL_INVALID_REQUEST, null, status(this));
        }
        synchronized (operationLock) {
            OperationRecord record = operations.get(requestId);
            if (record == null || record.callerUid != callerUid
                    || !record.user.equals(UserHandle.getUserHandleForUid(callerUid))) {
                return result(requestId, 0, BridgeV2.DENIED, BridgeV2.DETAIL_NOT_OWNER, null, status(this));
            }
            NeronResult current = reconcile(record);
            if (record.status != BridgeV2.PENDING_CONFIRMATION || record.detail == BridgeV2.DETAIL_REQUESTED) return current;
            record.confirmation.cancel();
            record.status = BridgeV2.CANCELLED;
            record.detail = BridgeV2.DETAIL_NONE;
            return reconcile(record);
        }
    }

    private NeronResult reconcile(OperationRecord record) {
        int flags = status(this);
        if (record.status == BridgeV2.PENDING_CONFIRMATION) {
            if (record.deviceName == null && matchesCurrent(record.request)) {
                record.status = BridgeV2.DONE;
                record.detail = BridgeV2.DETAIL_NONE;
            } else if (SystemClock.elapsedRealtime() > record.expiresAt) {
                record.confirmation.cancel();
                record.status = BridgeV2.EXPIRED;
                record.detail = BridgeV2.DETAIL_CONFIRMATION_EXPIRED;
            }
        }
        PendingIntent pending = record.status == BridgeV2.PENDING_CONFIRMATION
                ? record.confirmation : null;
        return result(record.request.requestId(), record.request.operation(), record.status,
                record.detail, pending, flags, record.expiresAt);
    }

    private static boolean sameRequest(NeronOperation left, NeronOperation right) {
        return left.operation() == right.operation() && left.enable() == right.enable()
                && left.value() == right.value();
    }

    private NeronResult result(String id, int operation, int status, int detail,
                               PendingIntent confirmation, int flags) {
        return result(id, operation, status, detail, confirmation, flags, 0L);
    }

    private NeronResult result(String id, int operation, int status, int detail,
                               PendingIntent confirmation, int flags, long expiresAt) {
        return new NeronResult(id == null ? "" : id, operation, status, flags,
                0, expiresAt, detail, confirmation);
    }

    private void trimOperations() {
        while (operations.size() > MAX_OPERATIONS) {
            Iterator<Map.Entry<String, OperationRecord>> iterator = operations.entrySet().iterator();
            if (!iterator.hasNext()) return;
            OperationRecord removed = iterator.next().getValue();
            removed.confirmation.cancel();
            iterator.remove();
        }
    }

    private PendingIntent operationPrompt(String requestId, int operation, boolean enable, int value, long issued) {
        return operationPrompt(requestId, operation, enable, value, issued, null);
    }

    private PendingIntent operationPrompt(String requestId, int operation, boolean enable, int value, long issued, String name) {
        Intent prompt = new Intent(this, WifiApprovalActivity.class)
                .putExtra("operation", operation)
                .putExtra("enable", enable)
                .putExtra("value", BridgePolicy.displayValue(operation, value))
                .putExtra("issued", issued);
        if (requestId != null) prompt.putExtra("requestId", requestId);
        if (name != null) prompt.putExtra("deviceName", name);
        int requestCode = requestId == null ? 0 : promptSequence.getAndIncrement();
        return PendingIntent.getActivity(this, requestCode, prompt,
                PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE
                        | PendingIntent.FLAG_CANCEL_CURRENT);
    }

    static void declineOperation(String requestId) {
        NeronSystemService service = instance;
        if (service == null || !BridgePolicy.validRequestId(requestId)) return;
        synchronized (service.operationLock) {
            OperationRecord record = service.operations.get(requestId);
            if (record == null || record.status != BridgeV2.PENDING_CONFIRMATION) return;
            record.status = BridgeV2.CANCELLED;
            record.detail = BridgeV2.DETAIL_NONE;
        }
    }

    static boolean confirmOperation(Intent prompt, java.util.function.BooleanSupplier change) {
        String requestId = prompt.getStringExtra("requestId");
        int operation = prompt.getIntExtra("operation", 0);
        if (requestId == null) return operation == BridgeV2.OP_WIFI && change.getAsBoolean();
        NeronSystemService service = instance;
        if (service == null || !BridgePolicy.validRequestId(requestId)) return false;
        synchronized (service.operationLock) {
            OperationRecord record = service.operations.get(requestId);
            if (record == null || record.status != BridgeV2.PENDING_CONFIRMATION
                    || record.detail == BridgeV2.DETAIL_REQUESTED || record.issuedAt != prompt.getLongExtra("issued", -1)
                    || SystemClock.elapsedRealtime() > record.expiresAt || record.request.operation() != operation
                    || record.request.enable() != prompt.getBooleanExtra("enable", false)
                    || !java.util.Objects.equals(record.deviceName, prompt.getStringExtra("deviceName"))
                    || BridgePolicy.displayValue(operation, record.request.value()) != prompt.getIntExtra("value", 0)) {
                return false;
            }
            boolean requested = change.getAsBoolean();
            if (!requested) {
                record.status = BridgeV2.FAILED;
                record.detail = BridgeV2.DETAIL_NOT_ALLOWED;
            } else {
                if (operation == BridgeV2.OP_RENAME || operation == BridgeV2.OP_AMBIENT
                        || operation == BridgeV2.OP_POWER_GESTURE
                        || operation == BridgeV2.OP_ROOT_DIAGNOSTIC) record.status = BridgeV2.DONE;
                else record.detail = BridgeV2.DETAIL_REQUESTED;
            }
            return requested;
        }
    }

    private static boolean supportedOperation(int flags, int operation) {
        return switch (operation) {
            case BridgeV2.OP_WIFI -> (flags & BridgePolicy.HAS_WIFI) != 0;
            case BridgeV2.OP_BLUETOOTH -> (flags & BridgePolicy.HAS_BLUETOOTH) != 0;
            case BridgeV2.OP_DND -> (flags & BridgePolicy.HAS_DND) != 0;
            case BridgeV2.OP_POWER_SAVE -> (flags & BridgePolicy.HAS_POWER_SAVE) != 0;
            case BridgeV2.OP_BRIGHTNESS -> (flags & BridgePolicy.HAS_BRIGHTNESS) != 0;
            case BridgeV2.OP_ROTATION -> (flags & BridgePolicy.HAS_ROTATION) != 0;
            case BridgeV2.OP_TIMEOUT -> (flags & BridgePolicy.HAS_TIMEOUT) != 0;
            default -> false;
        };
    }

    private boolean matchesCurrent(NeronOperation request) {
        int operation = request.operation();
        int value = BridgePolicy.displayValue(operation, request.value());
        if (operation == BridgeV2.OP_BRIGHTNESS) {
            return settingValue(Settings.System.SCREEN_BRIGHTNESS_MODE) == Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                    && settingValue(Settings.System.SCREEN_BRIGHTNESS) == value;
        }
        if (operation == BridgeV2.OP_TIMEOUT) return settingValue(Settings.System.SCREEN_OFF_TIMEOUT) == value;
        if (operation == BridgeV2.OP_ROTATION) {
            return settingValue(Settings.System.ACCELEROMETER_ROTATION) == (request.enable() ? 1 : 0);
        }
        if (operation == BridgeV2.OP_POWER_SAVE) {
            PowerManager power = getSystemService(PowerManager.class);
            return power != null && power.isPowerSaveMode() == request.enable();
        }
        return currentState(status(this), operation) == request.enable();
    }

    private int settingValue(String key) {
        try { return Settings.System.getInt(getContentResolver(), key, -1); }
        catch (SecurityException ignored) { return -1; }
    }

    private static boolean currentState(int flags, int operation) {
        return switch (operation) {
            case BridgeV2.OP_WIFI -> (flags & BridgePolicy.WIFI_ON) != 0;
            case BridgeV2.OP_BLUETOOTH -> (flags & BridgePolicy.BLUETOOTH_ON) != 0;
            case BridgeV2.OP_DND -> (flags & BridgePolicy.DND_ON) != 0;
            case BridgeV2.OP_POWER_SAVE -> (flags & BridgePolicy.POWER_SAVE_ON) != 0;
            case BridgeV2.OP_ROTATION -> (flags & BridgePolicy.ROTATION_ON) != 0;
            default -> false;
        };
    }

    private boolean canChangeOperation(int operation) {
        return switch (operation) {
            case BridgeV2.OP_WIFI -> canChangeWifi(this);
            case BridgeV2.OP_BLUETOOTH -> canChangeBluetooth(this);
            case BridgeV2.OP_DND -> canChangeDnd(this);
            case BridgeV2.OP_POWER_SAVE -> canChangePowerSave(this);
            case BridgeV2.OP_BRIGHTNESS, BridgeV2.OP_ROTATION, BridgeV2.OP_TIMEOUT -> canChangeSettings(this);
            default -> false;
        };
    }

    static boolean isRomPair(Context context) {
        if ((context.getApplicationInfo().flags & ApplicationInfo.FLAG_SYSTEM) == 0) return false;
        try {
            PackageManager pm = context.getPackageManager();
            return (pm.getApplicationInfo(BridgePolicy.CLIENT, 0).flags & ApplicationInfo.FLAG_SYSTEM) != 0
                    && pm.checkSignatures(BridgePolicy.CLIENT, context.getPackageName())
                    == PackageManager.SIGNATURE_MATCH;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    static boolean canChangeWifi(Context context) {
        UserManager users = context.getSystemService(UserManager.class);
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        if (users == null || keyguard == null) return false;
        boolean restricted = users.hasUserRestriction(UserManager.DISALLOW_CONFIG_WIFI)
                || users.hasUserRestriction(UserManager.DISALLOW_CHANGE_WIFI_STATE);
        return BridgePolicy.canChangeWifi(isRomPair(context), users.isSystemUser(), restricted,
                users.isUserUnlocked() && !keyguard.isKeyguardLocked(),
                context.checkSelfPermission(Manifest.permission.CHANGE_WIFI_STATE)
                        == PackageManager.PERMISSION_GRANTED);
    }

    static boolean canChangeBluetooth(Context context) {
        UserManager users = context.getSystemService(UserManager.class);
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        return users != null && keyguard != null && manager != null && manager.getAdapter() != null
                && isRomPair(context) && users.isSystemUser()
                && users.isUserUnlocked() && !keyguard.isKeyguardLocked()
                && context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                    == PackageManager.PERMISSION_GRANTED;
    }

    static boolean canChangeDnd(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        UserManager users = context.getSystemService(UserManager.class);
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        return manager != null && users != null && keyguard != null && isRomPair(context)
                && users.isSystemUser() && users.isUserUnlocked() && !keyguard.isKeyguardLocked()
                && manager.isNotificationPolicyAccessGranted();
    }

    static boolean canRename(Context context) {
        UserManager users = context.getSystemService(UserManager.class);
        KeyguardManager lock = context.getSystemService(KeyguardManager.class);
        return isRomPair(context) && users != null && users.isSystemUser() && users.isUserUnlocked()
                && lock != null && !lock.isKeyguardLocked()
                && context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED;
    }

    static boolean canChangeSettings(Context context) {
        UserManager users = context.getSystemService(UserManager.class);
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        return users != null && keyguard != null && isRomPair(context) && users.isSystemUser()
                && users.isUserUnlocked() && !keyguard.isKeyguardLocked()
                && Settings.System.canWrite(context);
    }

    static boolean canChangePowerSave(Context context) {
        UserManager users = context.getSystemService(UserManager.class);
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        PowerManager power = context.getSystemService(PowerManager.class);
        return users != null && keyguard != null && power != null && hasPowerSaveSetter()
                && isRomPair(context) && users.isSystemUser() && users.isUserUnlocked()
                && !keyguard.isKeyguardLocked()
                && context.checkSelfPermission("android.permission.POWER_SAVER")
                    == PackageManager.PERMISSION_GRANTED;
    }

    static boolean hasPowerSaveSetter() {
        try {
            PowerManager.class.getMethod("setPowerSaveModeEnabled", boolean.class);
            return true;
        } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
            return false;
        }
    }

    private static int status(Context context) {
        int flags = isRomPair(context) ? BridgePolicy.ROM : 0;
        WifiManager wifi = context.getSystemService(WifiManager.class);
        if (wifi != null && context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI)) {
            flags |= BridgePolicy.HAS_WIFI;
            if (wifi.isWifiEnabled()) flags |= BridgePolicy.WIFI_ON;
            if (canChangeWifi(context)) flags |= BridgePolicy.CONFIRM_WIFI;
        }
        BluetoothManager bluetooth = context.getSystemService(BluetoothManager.class);
        try {
            BluetoothAdapter adapter = bluetooth == null ? null : bluetooth.getAdapter();
            if (adapter != null) {
                flags |= BridgePolicy.HAS_BLUETOOTH;
                if (adapter.isEnabled()) flags |= BridgePolicy.BLUETOOTH_ON;
                if (canChangeBluetooth(context)) flags |= BridgePolicy.CONFIRM_BLUETOOTH;
            }
        } catch (SecurityException ignored) {
            // Hardware presence is not exposed when the service lacks the runtime grant.
        }
        if (Settings.System.canWrite(context)) {
            flags |= BridgePolicy.HAS_BRIGHTNESS | BridgePolicy.CONFIRM_BRIGHTNESS;
            flags |= BridgePolicy.HAS_ROTATION | BridgePolicy.CONFIRM_ROTATION;
            flags |= BridgePolicy.HAS_TIMEOUT | BridgePolicy.CONFIRM_TIMEOUT;
            try {
                if (Settings.System.getInt(context.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, 0) != 0)
                    flags |= BridgePolicy.ROTATION_ON;
            } catch (SecurityException ignored) {}
        }
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        if (notifications != null) {
            try {
                int filter = notifications.getCurrentInterruptionFilter();
                if (filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN) {
                    flags |= BridgePolicy.HAS_DND;
                    if (filter != NotificationManager.INTERRUPTION_FILTER_ALL) flags |= BridgePolicy.DND_ON;
                    if (canChangeDnd(context)) flags |= BridgePolicy.CONFIRM_DND;
                }
            } catch (SecurityException ignored) {}
        }
        PowerManager power = context.getSystemService(PowerManager.class);
        if (power != null && hasPowerSaveSetter()) {
            flags |= BridgePolicy.HAS_POWER_SAVE;
            if (power.isPowerSaveMode()) flags |= BridgePolicy.POWER_SAVE_ON;
            if (canChangePowerSave(context)) flags |= BridgePolicy.CONFIRM_POWER_SAVE;
        }
        AudioManager audio = context.getSystemService(AudioManager.class);
        if (audio != null) {
            for (AudioDeviceInfo input : audio.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                int type = input.getType();
                if (type == AudioDeviceInfo.TYPE_USB_DEVICE || type == AudioDeviceInfo.TYPE_USB_HEADSET
                        || type == AudioDeviceInfo.TYPE_USB_ACCESSORY) flags |= BridgePolicy.USB_INPUT;
                else if (type == AudioDeviceInfo.TYPE_WIRED_HEADSET) flags |= BridgePolicy.WIRED_INPUT;
            }
        }
        return flags;
    }
}
