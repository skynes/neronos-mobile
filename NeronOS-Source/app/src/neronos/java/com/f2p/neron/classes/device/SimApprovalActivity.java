package com.f2p.neron.classes.device;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.provider.Settings;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.euicc.DownloadableSubscription;
import android.telephony.euicc.EuiccManager;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import com.google.gson.JsonParser;
import java.util.Objects;
import net.skynes.neronos.SystemLink;
import net.skynes.neronos.bridge.BridgePolicy;
import net.skynes.neronos.bridge.ISimApproval;
import net.skynes.neronos.bridge.SimPolicy;

public final class SimApprovalActivity extends Activity {
    private static final int INITIAL = 101, RESOLVED = 102, SYSTEM = 104;
    private final java.util.concurrent.atomic.AtomicReference<String> handoff = new java.util.concurrent.atomic.AtomicReference<>();
    private final CancellationSignal auth = new CancellationSignal();
    private SimRequest request;
    private EditText code;
    private Button confirm;
    private EuiccManager manager;
    private boolean authenticated;
    static volatile boolean reviewing;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setHideOverlayWindows(true);
        request = SimRequest.pending(getIntent().getAction());
        if (saved != null || request == null || !request.authorized.getAsBoolean()) { finish(); return; }
        reviewing = true;
        HandsService.reset();
        setTitle("Проверка запроса SIM");
        var layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(20 * getResources().getDisplayMetrics().density);
        layout.setPadding(padding, padding, padding, padding);
        var message = new TextView(this);
        String warning = request.name.equals("nos_esim_delete_request")
                ? "Профиль будет удалён с телефона. Для восстановления может понадобиться новый QR-код оператора. Удаление не отменяет тариф."
                : "Возможны расходы по тарифу и прерывание связи.";
        message.setText(request.title + "\n\n" + warning + "\n\n" + instructions(request.name));
        layout.addView(message);
        if (request.name.equals("nos_esim_download_request") || request.name.equals(SimPolicy.INSTALL)) {
            code = new EditText(this);
            code.setHint("Код активации LPA:1$…");
            code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            code.setSaveEnabled(false);
            code.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
            code.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES);
            code.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(1024)});
            layout.addView(code);
        }
        var cancel = new Button(this);
        cancel.setText("Отмена");
        cancel.setOnClickListener(view -> finish());
        layout.addView(cancel);
        confirm = new Button(this, null, 0, com.f2p.neron.R.style.NeronAlertPrimary);
        confirm.setText(request.name.equals("nos_esim_delete_request") ? "Подтвердить удаление eSIM" : "Продолжить");
        confirm.setFilterTouchesWhenObscured(true);
        confirm.setOnClickListener(view -> {
            if (code != null && !validCode(code.getText().toString())) {
                code.setError("Нужен полный код активации оператора");
                return;
            }
            confirm.setEnabled(false);
            if (code != null) code.setEnabled(false);
            validate();
        });
        layout.addView(confirm);
        var scroll = new android.widget.ScrollView(this);
        scroll.addView(layout);
        setContentView(scroll);
        scroll.postDelayed(() -> {
            if (SimRequest.PENDING.equals(request.state)) finish();
        }, Math.max(0, request.created + SimRequest.TIMEOUT - SystemClock.elapsedRealtime()));
    }

    static boolean validCode(String value) {
        return SimPolicy.validCode(value);
    }

    private static String instructions(String name) {
        return switch (name) {
            case "nos_esim_setup_request" -> "В настройках выберите добавление SIM и сканируйте QR-код оператора только на телефоне.";
            case "nos_esim_download_request" -> "Код будет передан Android для загрузки профиля. Не отправляйте код в чат.";
            case SimPolicy.INSTALL -> "Android скачает и сразу включит профиль. Другая SIM может отключиться. Выбор SIM интернета — отдельная команда. Не отправляйте код в чат.";
            case SimPolicy.DATA -> "После подтверждения система выберет SIM для интернета. Если системных прав нет, завершите выбор в настройках Android.";
            case "nos_esim_delete_request" -> "Если откроются настройки, ещё раз проверьте профиль и выберите «Удалить eSIM» (Erase eSIM).";
            case "nos_esim_rename_request" -> "Если откроются настройки, проверьте профиль и нажмите на значок карандаша.";
            default -> "Если откроются настройки, проверьте профиль и измените «Использовать SIM» (Use this SIM).";
        };
    }

    private void validate() {
        java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            if (!request.authorized.getAsBoolean()) return null;
            String raw = SystemLink.INSTANCE.readSimStatus();
            if (raw == null) return null;
            var snapshot = JsonParser.parseString(raw).getAsJsonObject();
            var fresh = SimRequest.prepare(request.scope, request.name, request.args, snapshot, request.authorized);
            return fresh != null && Objects.equals(fresh.profile, request.profile) ? snapshot : null;
        }).whenCompleteAsync((snapshot, error) -> {
            if (isFinishing() || isDestroyed()) return;
            if (error != null || snapshot == null || !request.authorized.getAsBoolean()
                    || SimRequest.pending(request.id) != request || !isResumedForReview()) {
                end("blocked");
                return;
            }
            try {
                if (request.useSystem(snapshot)) {
                    systemOperation();
                    return;
                }
                boolean systemOnly = request.name.equals(SimPolicy.DELETE) || SimPolicy.edit(request.name);
                var info = request.profile == null || request.name.equals(SimPolicy.DATA) || systemOnly ? null
                        : SimRequest.managed(this, request.profile.get("subscription_id").getAsInt());
                if (!authenticated && (info != null || code != null || systemOnly)) {
                    authenticate();
                    return;
                }
                if (!request.transition(SimRequest.PENDING, SimRequest.RUNNING)) { finish(); return; }
                if (info == null && code == null) settings(); else submit(info);
            } catch (RuntimeException denied) { end("failed"); }
        }, getMainExecutor());
    }

    private void systemOperation() {
        int identifier = request.profile == null ? -1 : request.profile.get("subscription_id").getAsInt();
        var approval = new ISimApproval.Stub() {
            @Override public String claim(String id, String name, int target) {
                int caller = android.os.Binder.getCallingUid();
                long identity = android.os.Binder.clearCallingIdentity();
                try {
                    var packages = getPackageManager();
                    if (caller != packages.getPackageUid(BridgePolicy.SYSTEM, 0)
                            || packages.checkSignatures(BridgePolicy.SYSTEM, getPackageName()) != android.content.pm.PackageManager.SIGNATURE_MATCH
                            || !request.id.equals(id) || !request.name.equals(name) || identifier != target
                            || !request.authorized.getAsBoolean() || !isResumedForReview()
                            || !request.transition(SimRequest.PENDING, SimRequest.RUNNING)) return null;
                    return handoff.getAndSet(null);
                } catch (android.content.pm.PackageManager.NameNotFoundException unavailable) { return null; }
                finally { android.os.Binder.restoreCallingIdentity(identity); }
            }
        };
        var extras = new Bundle();
        extras.putBinder("approval", approval);
        extras.putLong("issued", SystemClock.elapsedRealtime());
        extras.putString("request_id", request.id);
        extras.putInt("subscription_id", identifier);
        if (SimPolicy.RENAME.equals(request.name)) {
            String nickname = request.args.get("nickname").getAsString();
            extras.putString("nickname", nickname);
            handoff.set(nickname);
        } else handoff.set(code == null ? "" : code.getText().toString());
        if (code != null) code.setText("");
        startActivityForResult(new Intent(request.name).setClassName(BridgePolicy.SYSTEM, SimPolicy.ACTIVITY)
                .putExtras(extras), SYSTEM);
    }

    private boolean isResumedForReview() {
        return !getSystemService(android.app.KeyguardManager.class).isKeyguardLocked() && reviewing;
    }

    private void authenticate() {
        new BiometricPrompt.Builder(this).setTitle("Подтвердите действие с eSIM").setSubtitle(request.title)
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG
                        | BiometricManager.Authenticators.DEVICE_CREDENTIAL).build()
                .authenticate(auth, getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                    @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                        authenticated = true;
                        validate();
                    }
                    @Override public void onAuthenticationError(int error, CharSequence message) {
                        if (!isDestroyed()) end("cancelled");
                    }
                });
    }

    static Intent settingsIntent(SimRequest request) {
        var intent = new Intent("android.settings.MANAGE_ALL_SIM_PROFILES_SETTINGS").setPackage("com.android.settings");
        if (request.profile != null) {
            int identifier = request.profile.get("subscription_id").getAsInt();
            intent.setAction(Settings.ACTION_NETWORK_OPERATOR_SETTINGS)
                    .putExtra("android.provider.extra.SUB_ID", identifier)
                    .putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, identifier);
        }
        return intent;
    }

    private void settings() {
        startActivity(settingsIntent(request));
        end("settings_opened");
    }

    private PendingIntent callback(int token) {
        return createPendingResult(token, new Intent(this, SimApprovalActivity.class), PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_MUTABLE);
    }

    private void submit(SubscriptionInfo info) {
        manager = getSystemService(EuiccManager.class);
        if (info != null) manager = manager.createForCardId(info.getCardId());
        if (!manager.isEnabled()) { end("unavailable"); return; }
        if (code != null) {
            var download = DownloadableSubscription.forActivationCode(code.getText().toString());
            code.setText("");
            manager.downloadSubscription(download, false, callback(INITIAL));
        } else {
            int identifier = info.getSubscriptionId();
            if ((info.getSimSlotIndex() >= 0) != request.profile.get("active").getAsBoolean()) { end("blocked"); return; }
            switch (request.name) {
                case "nos_esim_enable_request" -> manager.switchToSubscription(identifier, callback(INITIAL));
                default -> { end("blocked"); return; }
            }
        }
        confirm.setText("Ожидание ответа Android…");
    }

    @Override protected void onActivityResult(int token, int result, Intent data) {
        super.onActivityResult(token, result, data);
        if (token == SYSTEM && request != null) {
            handoff.set(null);
            String status = result == RESULT_OK && data != null ? data.getAction() : null;
            if (status == null || !SimRequest.RUNNING.equals(request.state)
                    && !"blocked".equals(status) && !"cancelled".equals(status) && !"expired".equals(status)) {
                status = SimRequest.RUNNING.equals(request.state) ? "unknown" : "cancelled";
            }
            end(status);
            return;
        }
        if ((token != INITIAL && token != RESOLVED) || request == null || !SimRequest.RUNNING.equals(request.state)) return;
        if (token == INITIAL && result == EuiccManager.EMBEDDED_SUBSCRIPTION_RESULT_RESOLVABLE_ERROR
                && data != null && request.authorized.getAsBoolean()) {
            try {
                manager.startResolutionActivity(this, 103, data, callback(RESOLVED));
                return;
            } catch (android.content.IntentSender.SendIntentException | RuntimeException denied) { end("failed"); return; }
        }
        end(result == EuiccManager.EMBEDDED_SUBSCRIPTION_RESULT_OK ? "android_reported_success" : "failed");
    }

    private void end(String status) {
        if (!request.transition(SimRequest.RUNNING, status)) request.transition(SimRequest.PENDING, status);
        if (!status.equals("settings_opened") && !status.equals("cancelled")) Toast.makeText(this,
                switch (status) {
                    case "android_reported_success" -> "Android подтвердил операцию eSIM";
                    case "data_selected" -> "SIM для мобильного интернета выбрана";
                    case "activation_observed" -> "eSIM активна";
                    case "disable_observed" -> "eSIM отключена, профиль сохранён";
                    case "rename_observed" -> "Имя eSIM изменено";
                    case "deletion_observed" -> "eSIM удалена с телефона";
                    case "deletion_unverified" -> "Удаление не подтверждено. Проверьте список eSIM, не повторяйте запрос.";
                    default -> "Операция SIM не подтверждена. Проверьте состояние перед повтором.";
                },
                Toast.LENGTH_LONG).show();
        finish();
    }

    @Override protected void onDestroy() {
        handoff.set(null);
        auth.cancel();
        if (code != null) code.setText("");
        if (request != null) {
            reviewing = false;
            request.transition(SimRequest.PENDING, "cancelled");
            request.transition(SimRequest.RUNNING, "unknown");
        }
        super.onDestroy();
    }
}
