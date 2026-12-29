package com.f2p.neron.classes.device;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.view.WindowManager;
import android.widget.Toast;
import com.google.gson.JsonObject;
import java.util.UUID;
import net.skynes.neronos.PhoneHealth;

public final class DiagnosticsActivity extends Activity {
    private record Request(String id, String ticket, String grant, OsWorkerSession session, long expires) {
        boolean allowed(Context context) {
            return SystemClock.elapsedRealtime() < expires && OsWorkerService.visible(context)
                    && grant.equals(RemoteAccess.handsGrant(context));
        }
    }

    private static Request pending;
    private final CancellationSignal auth = new CancellationSignal();

    static synchronized JsonObject offer(Context app, OsWorkerSession session, String ticket) {
        var result = new JsonObject();
        result.addProperty("status", "blocked");
        String grant = RemoteAccess.handsGrant(app);
        if (grant == null || !ticket.matches("[0-9a-f]{24}") || !OsWorkerService.visible(app)
                || pending != null && pending.allowed(app)) return result;
        var request = new Request(UUID.randomUUID().toString(), ticket, grant, session, SystemClock.elapsedRealtime() + 180000);
        var intent = new Intent(app, DiagnosticsActivity.class).setAction(request.id());
        var tap = PendingIntent.getActivity(app, 0, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
        var notification = new Notification.Builder(app, OsWorkerService.CHANNEL)
                .setContentTitle("Диагностика для поддержки Neron")
                .setContentText("Проверить отчёт для обращения №" + ticket)
                .setVisibility(Notification.VISIBILITY_SECRET).setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentIntent(tap).setAutoCancel(true).setTimeoutAfter(180000).build();
        app.getSystemService(NotificationManager.class).notify("support-diagnostics", 1, notification);
        pending = request;
        result.addProperty("status", "pending_confirmation");
        return result;
    }

    private static synchronized Request take(String id) {
        if (pending == null || !pending.id().equals(id)) return null;
        var request = pending;
        pending = null;
        return request;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        Request request = take(getIntent().getAction());
        if (request == null || !request.allowed(this)) { finish(); return; }
        var app = getApplicationContext();
        OsPlatform.WORKER.execute(() -> {
            try {
                var snapshot = PhoneHealth.supportSnapshot(app);
                snapshot.add("worker_events", request.session().events());
                String report = new org.json.JSONObject(snapshot.toString()).toString(2);
                runOnUiThread(() -> preview(request, snapshot.toString(), report));
            } catch (Exception unavailable) {
                runOnUiThread(() -> complete(false));
            }
        });
    }

    private void preview(Request request, String report, String preview) {
        if (isDestroyed() || isFinishing() || !request.allowed(this)) { finish(); return; }
        var dialog = new AlertDialog.Builder(this).setTitle("Обращение №" + request.ticket())
                .setMessage("Отправить в приватный тикет данные ОС, состояние телефона, журнал завершений Neron, ошибки связи и статистику MCP с последними вызовами (источник, время, результат, без аргументов и ответов)? Содержимое файла:\n\n" + preview)
                .setNegativeButton("Отмена", (view, button) -> finish()).setOnCancelListener(view -> finish())
                .setPositiveButton("Подтвердить", (view, button) -> authenticate(request, report)).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }

    private void authenticate(Request request, String report) {
        new BiometricPrompt.Builder(this).setTitle("Отправить диагностику Neron")
                .setSubtitle("Приватное обращение №" + request.ticket())
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG
                        | BiometricManager.Authenticators.DEVICE_CREDENTIAL).build()
                .authenticate(auth, getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                    @Override public void onAuthenticationError(int code, CharSequence message) { finish(); }
                    @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                        var app = getApplicationContext();
                        OsPlatform.WORKER.execute(() -> {
                            try {
                                var client = OsPlatform.client(app, () -> !auth.isCanceled() && request.allowed(app));
                                client.attachDiagnostics(request.session().linked, request.ticket(), report);
                                runOnUiThread(() -> complete(true));
                            } catch (Exception unavailable) {
                                runOnUiThread(() -> complete(false));
                            }
                        });
                    }
                });
    }

    private void complete(boolean success) {
        Toast.makeText(this, success ? "Диагностика прикреплена" : "Отправка не подтверждена. Проверьте вложения обращения.", Toast.LENGTH_LONG).show();
        finish();
    }

    @Override protected void onDestroy() {
        auth.cancel();
        super.onDestroy();
    }
}
