package net.skynes.neronos.system;

import android.app.Activity;
import android.app.KeyguardManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.os.UserManager;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.euicc.DownloadableSubscription;
import android.telephony.euicc.EuiccManager;
import android.view.WindowManager;
import android.widget.TextView;
import java.util.HashSet;
import java.util.Set;
import net.skynes.neronos.bridge.BridgePolicy;
import net.skynes.neronos.bridge.ISimApproval;
import net.skynes.neronos.bridge.SimPolicy;

public final class SimOperationActivity extends Activity {
    private static final int INITIAL = 21, RESOLVED = 22;
    private final CancellationSignal auth = new CancellationSignal();
    private final Set<Integer> previous = new HashSet<>();
    private String operation;
    private String nickname;
    private int identifier;
    private SubscriptionManager subscriptions;
    private EuiccManager euicc;
    private ISimApproval approval;
    private SubscriptionInfo original;
    private boolean submitted, resolving, selecting;
    private TextView progress;
    private static volatile SimOperationActivity reviewing;

    static boolean inReview() { return reviewing != null; }

    static boolean canManage(Context context) {
        return context.checkSelfPermission("android.permission.WRITE_EMBEDDED_SUBSCRIPTIONS") == PackageManager.PERMISSION_GRANTED;
    }

    static boolean canSelect(Context context) {
        if (context.checkSelfPermission("android.permission.MODIFY_PHONE_STATE") != PackageManager.PERMISSION_GRANTED) return false;
        try {
            SubscriptionManager.class.getMethod("setDefaultDataSubId", int.class);
            return true;
        } catch (ReflectiveOperationException | SecurityException missing) { return false; }
    }

    static boolean canEdit(Context context) {
        return canManage(context) && context.checkSelfPermission("android.permission.READ_PRIVILEGED_PHONE_STATE")
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean deletionAllowed(SubscriptionInfo info) {
        return same(info) && allowed(info) && canEdit(this) && info.getCardId() >= 0
                && info.getSimSlotIndex() == SubscriptionManager.INVALID_SIM_SLOT_INDEX
                && !subscriptions.isActiveSubscriptionId(identifier)
                && SimPolicy.deletionTarget(identifier, original.getIccId(), info.getIccId(),
                        SubscriptionManager.getDefaultDataSubscriptionId(), SubscriptionManager.getActiveDataSubscriptionId());
    }

    private boolean editAllowed(SubscriptionInfo info) {
        if (!same(info) || !allowed(info) || !canEdit(this) || info.getSimSlotIndex() != original.getSimSlotIndex()) return false;
        boolean active = info.getSimSlotIndex() >= 0;
        if (!SimPolicy.sameEditTarget(original.getIccId(), info.getIccId(), info.getCardId(),
                original.getPortIndex(), info.getPortIndex(), active)) return false;
        if (!active) return !subscriptions.isActiveSubscriptionId(identifier);
        var live = subscriptions.getActiveSubscriptionInfo(identifier);
        return same(live) && live.getPortIndex() == info.getPortIndex() && live.getSimSlotIndex() == info.getSimSlotIndex()
                && info.getIccId().equals(live.getIccId());
    }

    private boolean trusted() {
        var users = getSystemService(UserManager.class);
        return BridgePolicy.CLIENT.equals(getCallingPackage()) && users.isSystemUser() && users.isUserUnlocked()
                && !users.hasUserRestriction(UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS)
                && !getSystemService(KeyguardManager.class).isKeyguardLocked()
                && getPackageManager().checkSignatures(BridgePolicy.CLIENT, getPackageName()) == PackageManager.SIGNATURE_MATCH;
    }

    private SubscriptionInfo profile() {
        for (var info : subscriptions.getAllSubscriptionInfoList()) {
            if (info.getSubscriptionId() == identifier && !info.isOpportunistic()
                    && (info.getSimSlotIndex() >= 0 || info.isEmbedded() && info.getCardId() >= 0)) return info;
        }
        return null;
    }

    private boolean allowed(SubscriptionInfo info) {
        if (SimPolicy.INSTALL.equals(operation)) return identifier == -1 && euicc != null && euicc.isEnabled();
        return info != null && SimPolicy.allowed(operation, identifier, info.isEmbedded(), info.getSimSlotIndex() >= 0,
                canManage(this) && euicc != null && euicc.isEnabled(), canSelect(this));
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setHideOverlayWindows(true);
        try {
            if (saved != null || !trusted()) { finish(); return; }
            synchronized (SimProvisionJob.class) {
                if (SimProvisionJob.busy() || inReview()) { complete("blocked"); return; }
                reviewing = this;
            }
            var extras = getIntent().getExtras();
            if (extras == null || !BridgePolicy.freshConfirmation(extras.getLong("issued", -1), SystemClock.elapsedRealtime())) {
                finish(); return;
            }
            operation = getIntent().getAction();
            identifier = extras.getInt("subscription_id", -1);
            approval = ISimApproval.Stub.asInterface(extras.getBinder("approval"));
            subscriptions = getSystemService(SubscriptionManager.class);
            euicc = getSystemService(EuiccManager.class);
            original = identifier > 0 ? profile() : null;
            if (approval == null || !allowed(original)) { complete("blocked"); return; }
            boolean deleting = SimPolicy.DELETE.equals(operation);
            boolean renaming = SimPolicy.RENAME.equals(operation);
            boolean disabling = SimPolicy.DISABLE.equals(operation);
            nickname = extras.getString("nickname");
            if (renaming && !SimPolicy.validNickname(nickname) || SimPolicy.edit(operation) && !editAllowed(original)) {
                complete("blocked"); return;
            }
            if (deleting && !deletionAllowed(original)) { complete("blocked"); return; }
            String title = deleting ? "Удалить eSIM " + identifier + " без возможности отмены?"
                    : disabling ? "Отключить eSIM " + identifier + " без удаления?"
                    : renaming ? "Переименовать eSIM " + identifier + "?"
                    : SimPolicy.INSTALL.equals(operation) ? "Скачать и включить eSIM"
                    : (SimPolicy.DATA.equals(operation) ? (original.getSimSlotIndex() < 0 ? "Включить и выбрать для интернета " : "Интернет через ") : "Включить ")
                    + (original.isEmbedded() ? "eSIM " : "SIM ") + identifier;
            setTitle(title);
            progress = new TextView(this);
            progress.setPadding(40, 40, 40, 40);
            progress.setText("Ожидание подтверждения владельца");
            setContentView(progress);
            progress.postDelayed(() -> { if (!submitted && !isFinishing()) complete("expired"); }, 120000);
            new BiometricPrompt.Builder(this).setTitle(title)
                    .setDescription(deleting ? "Профиль исчезнет с телефона. Может понадобиться новый QR-код. Тариф не отменяется."
                            : renaming ? "Новое имя: «" + nickname + "». Активность профиля не изменится."
                            : disabling ? "Связь и мобильный интернет через эту eSIM отключатся. Профиль останется на телефоне."
                            : "Возможны расходы по тарифу и потеря связи. Подтвердите только свой запрос.")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG
                            | BiometricManager.Authenticators.DEVICE_CREDENTIAL).build()
                    .authenticate(auth, getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                        @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) { execute(); }
                        @Override public void onAuthenticationError(int error, CharSequence message) {
                            if (!submitted) complete("cancelled");
                        }
                    });
        } catch (RuntimeException denied) { complete("blocked"); }
    }

    private boolean same(SubscriptionInfo info) {
        return info != null && original != null && info.getCardId() == original.getCardId()
                && info.isEmbedded() == original.isEmbedded() && info.getCarrierId() == original.getCarrierId();
    }

    private void execute() {
        if (submitted || isFinishing() || isDestroyed()) return;
        try {
            var current = original == null ? null : profile();
            if (!trusted() || !allowed(current) || original != null && (!same(current)
                    || current.getSimSlotIndex() != original.getSimSlotIndex())) { complete("blocked"); return; }
            String value = approval.claim(getIntent().getStringExtra("request_id"), operation, identifier);
            if (value == null || !trusted()) { complete("blocked"); return; }
            submitted = true;
            progress.setText("Ожидание ответа мобильной сети…");
            progress.postDelayed(() -> complete("unknown"), 180000);
            if (SimPolicy.INSTALL.equals(operation)) {
                if (!SimPolicy.validCode(value)) { complete("blocked"); return; }
                for (var info : subscriptions.getAllSubscriptionInfoList()) previous.add(info.getSubscriptionId());
                euicc.downloadSubscription(DownloadableSubscription.forActivationCode(value), true, callback(INITIAL));
            } else if (SimPolicy.edit(operation)) {
                euicc = euicc.createForCardId(original.getCardId());
                if (!editAllowed(profile()) || !trusted()) { complete("blocked"); return; }
                if (SimPolicy.RENAME.equals(operation)) {
                    if (!nickname.equals(value)) { complete("blocked"); return; }
                    euicc.updateSubscriptionNickname(identifier, nickname, callback(INITIAL));
                } else {
                    euicc.switchToSubscription(SubscriptionManager.INVALID_SUBSCRIPTION_ID, original.getPortIndex(), callback(INITIAL));
                }
            } else if (SimPolicy.DELETE.equals(operation)) {
                euicc = euicc.createForCardId(original.getCardId());
                if (!deletionAllowed(profile()) || !trusted()) { complete("blocked"); return; }
                euicc.deleteSubscription(identifier, callback(INITIAL));
            } else if (current.getSimSlotIndex() < 0) {
                euicc = euicc.createForCardId(current.getCardId());
                euicc.switchToSubscription(identifier, callback(INITIAL));
            } else select();
        } catch (android.os.RemoteException | RuntimeException denied) { complete(submitted ? "unknown" : "blocked"); }
    }

    private PendingIntent callback(int token) {
        return createPendingResult(token, new Intent(this, SimOperationActivity.class),
                PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_MUTABLE);
    }

    @Override protected void onActivityResult(int token, int result, Intent data) {
        super.onActivityResult(token, result, data);
        if (!submitted || token != (resolving ? RESOLVED : INITIAL) || isFinishing()) return;
        try {
            if (SimPolicy.edit(operation)) {
                if (result == EuiccManager.EMBEDDED_SUBSCRIPTION_RESULT_OK) verifyEdit(30);
                else complete("failed");
                return;
            }
            if (SimPolicy.DELETE.equals(operation)) {
                if (result == EuiccManager.EMBEDDED_SUBSCRIPTION_RESULT_OK) verifyDeletion(30);
                else complete("failed");
                return;
            }
            if (!resolving && result == EuiccManager.EMBEDDED_SUBSCRIPTION_RESULT_RESOLVABLE_ERROR && data != null && trusted()) {
                resolving = true;
                euicc.startResolutionActivity(this, 23, data, callback(RESOLVED));
                return;
            }
            if (result != EuiccManager.EMBEDDED_SUBSCRIPTION_RESULT_OK) { complete("failed"); return; }
            verifyActivation(30);
        } catch (android.content.IntentSender.SendIntentException | RuntimeException error) { complete("unknown"); }
    }

    private void verifyEdit(int remaining) {
        if (isFinishing() || isDestroyed()) return;
        boolean rename = SimPolicy.RENAME.equals(operation);
        String unverified = rename ? "rename_unverified" : "disable_unverified";
        try {
            var info = profile();
            if (same(info) && original.getIccId().equals(info.getIccId())) {
                if (rename && info.getDisplayName() != null && nickname.contentEquals(info.getDisplayName())) {
                    complete("rename_observed"); return;
                }
                if (!rename && info.getSimSlotIndex() == SubscriptionManager.INVALID_SIM_SLOT_INDEX
                        && !subscriptions.isActiveSubscriptionId(identifier)) { complete("disable_observed"); return; }
            }
            if (remaining == 0) complete(unverified);
            else progress.postDelayed(() -> verifyEdit(remaining - 1), 1000);
        } catch (RuntimeException unavailable) { complete(unverified); }
    }

    private void verifyDeletion(int remaining) {
        if (isFinishing() || isDestroyed()) return;
        try {
            if (!canEdit(this) || !euicc.isEnabled()) { complete("deletion_unverified"); return; }
            for (var info : subscriptions.getAllSubscriptionInfoList()) {
                if (!info.isEmbedded()) continue;
                if (info.getIccId() == null || info.getIccId().isBlank()) { complete("deletion_unverified"); return; }
                if (info.getSubscriptionId() == identifier || original.getIccId().equals(info.getIccId())) {
                    if (remaining == 0) complete("deletion_unverified");
                    else progress.postDelayed(() -> verifyDeletion(remaining - 1), 1000);
                    return;
                }
            }
            complete("deletion_observed");
        } catch (RuntimeException unavailable) { complete("deletion_unverified"); }
    }

    private void verifyActivation(int remaining) {
        if (isFinishing() || isDestroyed()) return;
        try {
            if (SimPolicy.INSTALL.equals(operation)) {
                int added = 0;
                for (var info : subscriptions.getCompleteActiveSubscriptionInfoList()) {
                    if (info.isEmbedded() && !previous.contains(info.getSubscriptionId())) added++;
                }
                if (added == 1) { complete("activation_observed"); return; }
                if (added > 1) { complete("unknown"); return; }
            } else {
                var info = profile();
                if (same(info) && info.getSimSlotIndex() >= 0) {
                    if (SimPolicy.DATA.equals(operation)) select(); else complete("activation_observed");
                    return;
                }
            }
            if (remaining == 0) complete("activation_unverified");
            else progress.postDelayed(() -> verifyActivation(remaining - 1), 1000);
        } catch (RuntimeException unavailable) { complete("unknown"); }
    }

    private void select() {
        if (selecting) return;
        selecting = true;
        try {
            var active = subscriptions.getActiveSubscriptionInfo(identifier);
            if (!same(active) || !trusted() || !canSelect(this) || !SimPolicy.DATA.equals(operation)) {
                complete("data_not_selected"); return;
            }
            if (SubscriptionManager.getDefaultDataSubscriptionId() != identifier) {
                SubscriptionManager.class.getMethod("setDefaultDataSubId", int.class).invoke(subscriptions, identifier);
            }
            verifySelection(30);
        } catch (ReflectiveOperationException | RuntimeException unavailable) { complete("data_unverified"); }
    }

    private void verifySelection(int remaining) {
        if (isFinishing() || isDestroyed()) return;
        try {
            if (SimPolicy.selected(identifier, SubscriptionManager.getDefaultDataSubscriptionId(),
                    SubscriptionManager.getActiveDataSubscriptionId()) && same(subscriptions.getActiveSubscriptionInfo(identifier))) {
                complete("data_selected");
            } else if (remaining == 0) complete("data_unverified");
            else progress.postDelayed(() -> verifySelection(remaining - 1), 1000);
        } catch (RuntimeException unavailable) { complete("data_unverified"); }
    }

    private void complete(String outcome) {
        if (isFinishing() || isDestroyed()) return;
        setResult(RESULT_OK, new Intent().setAction(outcome));
        finish();
    }

    @Override protected void onDestroy() {
        if (reviewing == this) reviewing = null;
        auth.cancel();
        if (progress != null) progress.setText("");
        super.onDestroy();
    }
}
