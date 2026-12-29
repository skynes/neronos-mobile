package com.f2p.neron.classes.device;

import android.content.ActivityNotFoundException;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.browser.customtabs.CustomTabsIntent;

import com.f2p.neron.R;
import com.f2p.neron.classes.device.OsRegistration.Login;
import com.f2p.neron.classes.device.OsRegistration.State;

import java.time.Duration;
import java.time.Instant;

/** Non-exported. The browser can authorize an attempt but cannot trigger the final signature. */
public class OsAccountActivity extends AppCompatActivity {
    private OsRegistration client;
    private State state;
    private Login login;
    private TextView status, message, code;
    private Button start;
    private Button worker;
    private android.widget.CheckBox boot;
    private boolean browser, returned, resumed, busy;
    private int generation;
    private final Runnable expire = () -> cancel(R.string.os_expired);

    OsRegistration createClient() { return OsPlatform.client(this); }
    boolean owner() { return OsPlatform.owner(this); }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setDecorFitsSystemWindows(false);
        setContentView(R.layout.neron_os_account);
        findViewById(R.id.os_screen).setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        client = createClient();
        status = findViewById(R.id.os_status);
        message = findViewById(R.id.os_message);
        code = findViewById(R.id.os_code);
        start = findViewById(R.id.os_start);
        worker = findViewById(R.id.os_worker);
        boot = findViewById(R.id.os_worker_boot);
        boot.setOnClickListener(view -> {
            if (resumed && hasWindowFocus()) OsWorkerService.remember(this, state, boot.isChecked());
            boot.setChecked(OsWorkerService.remembered(this, state));
        });
        OsWorkerService.enabled.observe(this, active -> {
            worker.setText(active ? R.string.os_worker_stop : R.string.os_worker_start);
            if (resumed) showWorker(active);
        });
        worker.setOnClickListener(view -> {
            if (!OsPlatform.LOCAL || !resumed || !hasWindowFocus()) return;
            if (Boolean.TRUE.equals(OsWorkerService.enabled.getValue())) OsWorkerService.stop(this);
            else if (!busy && state != null && state.linked()) {
                if (!RemoteAccess.enabled(this)) {
                    startActivity(new android.content.Intent(this, net.skynes.neronos.lanmcp.LanActivity.class));
                } else if (!OsWorkerService.visible(this)) {
                    message.setText(R.string.os_worker_permission);
                    requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 12408);
                } else if (!OsWorkerService.start(this, state)) message.setText(R.string.os_offline);
            }
        });
        start.setOnClickListener(v -> {
            State shown = state;
            if (hasWindowFocus()) {
                RemoteAccess.setEnabled(this, false);
                run(() -> client.start(shown));
            }
        });
        findViewById(R.id.os_refresh).setOnClickListener(v -> refresh());
        findViewById(R.id.os_browse).setOnClickListener(v -> openBrowser());
        findViewById(R.id.os_verify).setOnClickListener(v -> poll());
        findViewById(R.id.os_bind).setOnClickListener(v -> {
            Login approved = login;
            if (hasWindowFocus() && approved != null && approved.approved()) {
                run(() -> {
                    client.confirm(approved);
                    OsRegistrationJob.schedule(getApplicationContext(), true);
                    return null;
                });
            }
        });
        findViewById(R.id.os_cancel).setOnClickListener(v -> cancel(0));
        findViewById(R.id.os_logout).setOnClickListener(v -> {
            RemoteAccess.setEnabled(this, false);
            State shown = state;
            if (hasWindowFocus()) run(() -> {
                client.requestLogout(shown);
                getMainExecutor().execute(() -> OsRegistrationJob.schedule(getApplicationContext()));
                client.synchronize(false);
                return null;
            });
        });
        findViewById(R.id.os_local).setOnClickListener(v -> finish());
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (!owner()) {
            status.setText(R.string.os_owner);
            return;
        }
        if (browser && login != null) {
            browser = false;
            returned = true;
            poll();
        } else refresh();
    }

    @Override protected void onPause() {
        resumed = false;
        generation++;
        busy = false;
        if (!browser) {
            code.removeCallbacks(expire);
            login = null;
        }
        code.setText("");
        message.setText("");
        status.setText("");
        super.onPause();
    }

    @Override protected void onDestroy() {
        code.removeCallbacks(expire);
        login = null;
        super.onDestroy();
    }

    private void openBrowser() {
        if (!hasWindowFocus() || login == null || login.approved() || busy) return;
        if (!login.expires.isAfter(Instant.now())) { cancel(R.string.os_expired); return; }
        try {
            browser = true;
            new CustomTabsIntent.Builder().setShareState(CustomTabsIntent.SHARE_STATE_OFF).build()
                    .launchUrl(this, Uri.parse(login.browserUrl()));
        } catch (ActivityNotFoundException | SecurityException error) {
            cancel(R.string.home_unavailable);
        }
    }

    private void poll() {
        Login waiting = login;
        if (waiting == null || waiting.approved()) return;
        if (!waiting.expires.isAfter(Instant.now())) { cancel(R.string.os_expired); return; }
        run(() -> client.poll(waiting));
    }

    private void refresh() {
        run(() -> { client.synchronize(true); return null; });
    }

    private void cancel(int reason) {
        generation++;
        busy = browser = returned = false;
        login = null;
        show(reason);
    }

    private interface Work { Login perform() throws Exception; }

    private void showWorker(boolean active) {
        boot.setVisibility(OsPlatform.LOCAL && state != null && state.linked()
                && (active || OsWorkerService.remembered(this, state)) ? View.VISIBLE : View.GONE);
        boot.setChecked(OsWorkerService.remembered(this, state));
        boot.setEnabled(!busy && login == null);
        visible(R.id.os_worker, OsPlatform.LOCAL && (active || (!busy && login == null && state != null && state.linked())));
    }

    private void run(Work work) {
        if (!resumed || busy || !owner()) return;
        int ticket = ++generation;
        busy = true;
        show(0);
        OsPlatform.WORKER.execute(() -> {
            Login result = null;
            int error = 0;
            try {
                result = work.perform();
            } catch (OsPlatform.Deferred deferred) {
                error = switch (deferred.requirement) {
                    case SETUP -> R.string.os_setup;
                    case UNLOCK -> R.string.os_unlock;
                    case INTERNET -> R.string.os_offline;
                    case SERVICE -> R.string.os_service;
                    case OWNER -> R.string.os_owner;
                };
            } catch (OsRegistration.Rejected rejected) {
                error = rejected.conflict ? R.string.os_conflict : R.string.os_problem;
            } catch (Exception unavailable) {
                error = R.string.os_problem;
            }
            State saved = null;
            try { saved = client.cached(); } catch (Exception unavailable) { error = R.string.os_problem; }
            Login next = result;
            State current = saved;
            int notice = error;
            getMainExecutor().execute(() -> {
                if (ticket != generation || !resumed || isFinishing()) return;
                busy = false;
                state = current;
                login = notice == 0 ? next : null;
                if (login == null) returned = false;
                if (notice == R.string.os_offline && (current == null || current.pending())) {
                    OsRegistrationJob.schedule(getApplicationContext());
                }
                show(notice);
            });
        });
    }

    private void show(int error) {
        code.removeCallbacks(expire);
        boolean idle = !busy && login == null;
        boolean linked = state != null && state.linked();
        boolean waiting = !busy && login != null && !login.approved();
        boolean confirm = !busy && login != null && login.approved();
        start.setText(linked ? R.string.os_switch : R.string.os_sign_in);
        visible(R.id.os_start, idle && error == 0 && state != null && !state.pending());
        visible(R.id.os_refresh, idle);
        visible(R.id.os_logout, idle && linked);
        showWorker(Boolean.TRUE.equals(OsWorkerService.enabled.getValue()));
        visible(R.id.os_browse, waiting);
        visible(R.id.os_verify, waiting && returned);
        visible(R.id.os_bind, confirm);
        visible(R.id.os_cancel, waiting || confirm);
        visible(R.id.os_code, waiting || confirm);
        status.setText(busy ? getString(R.string.os_busy)
                : state == null ? getString(R.string.os_not_ready)
                : state.pending() ? getString(R.string.os_pending)
                : linked ? getString(R.string.os_linked, state.label()) : getString(R.string.os_local));
        code.setText("");
        message.setText(error == 0 || (state != null && state.pending()) ? "" : getString(error));
        if (waiting || confirm) {
            code.setText(login.fingerprint());
            message.setText(confirm ? getString(R.string.os_review, login.label) : getString(R.string.os_fingerprint));
            code.postDelayed(expire, Math.max(0, Duration.between(Instant.now(), login.expires).toMillis()));
        }
    }

    private void visible(int id, boolean value) {
        findViewById(id).setVisibility(value ? View.VISIBLE : View.GONE);
    }
}
