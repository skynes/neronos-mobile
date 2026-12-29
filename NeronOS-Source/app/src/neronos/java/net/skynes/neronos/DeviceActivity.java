package net.skynes.neronos;

import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.f2p.neron.BuildConfig;
import com.f2p.neron.R;
import com.f2p.neron.classes.agent.NeronAgentCore;
import com.f2p.neron.classes.capabilities.ApprovalStore;
import com.f2p.neron.classes.capabilities.NeronCapabilityBroker;
import com.f2p.neron.classes.capabilities.PolicyEngine;
import com.f2p.neron.classes.device.DeviceSession;
import com.f2p.neron.classes.device.DeviceSession.Failure;
import com.f2p.neron.classes.device.DeviceSession.Offer;
import com.f2p.neron.classes.device.DeviceSession.Status;

import org.json.JSONObject;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Manual checks only. Returning to the activity loads local status, never a saved decision. */
public class DeviceActivity extends AppCompatActivity {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private final ApprovalStore approvals = new ApprovalStore(SystemClock::elapsedRealtime);
    private final Runnable expire = () -> dismiss(R.string.device_expired);
    private DeviceSession session;
    private TextView status, message, details, request;
    private EditText code;
    private View enroll, linked, card, check, retry, rotate;
    private boolean busy, resumed;
    private int page;
    private volatile long focus;
    private record Preview(Offer offer, PolicyEngine.Step step, long focus, long deadline) {}
    private Preview preview;

    DeviceSession createSession() { return new DeviceSession(this, BuildConfig.VERSION_NAME); }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setDecorFitsSystemWindows(false);
        setContentView(R.layout.neron_device);
        findViewById(R.id.device_screen).setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    | WindowInsets.Type.ime());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        session = createSession();
        status = findViewById(R.id.device_status);
        message = findViewById(R.id.device_message);
        details = findViewById(R.id.device_details);
        request = findViewById(R.id.device_request);
        code = findViewById(R.id.device_code);
        enroll = findViewById(R.id.device_enroll);
        linked = findViewById(R.id.device_linked);
        card = findViewById(R.id.device_card);
        check = findViewById(R.id.device_check);
        retry = findViewById(R.id.device_retry);
        rotate = findViewById(R.id.device_rotate);
        findViewById(R.id.device_back).setOnClickListener(v -> finish());
        findViewById(R.id.device_pair).setOnClickListener(v -> pair());
        code.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            pair();
            return true;
        });
        check.setOnClickListener(v -> run(R.string.device_empty, () -> {
            session.heartbeat();
            List<Offer> offers = session.offers();
            return offers.isEmpty() ? null : offers.get(0);
        }));
        rotate.setOnClickListener(v -> run(R.string.device_rotated, () -> { session.rotate(); return null; }));
        retry.setOnClickListener(v -> run(R.string.device_sent, () -> { session.retry(); return null; }));
        findViewById(R.id.device_cancel).setOnClickListener(v -> dismiss(R.string.device_cancelled));
        findViewById(R.id.device_confirm).setOnClickListener(v -> confirm());
        findViewById(R.id.device_revoke).setOnClickListener(v -> {
            if (preview != null) dismiss(R.string.device_cancelled);
            new AlertDialog.Builder(this).setTitle(R.string.device_revoke)
                    .setMessage(R.string.device_revoke_warning)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.device_revoke, (dialog, which) ->
                            run(R.string.device_revoked, () -> { session.revoke(); return null; })).show();
        });
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        busy = false;
        run(0, () -> null);
    }

    @Override protected void onPause() {
        resumed = false;
        page++;
        invalidatePreview();
        code.getText().clear();
        super.onPause();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus && session != null) invalidatePreview();
    }

    private void invalidatePreview() {
        focus++;
        session.cancelOffers();
        if (preview != null) dismiss(R.string.device_expired);
    }

    private void pair() {
        if (!resumed || busy || !hasWindowFocus()) return;
        String pairingCode = code.getText().toString().trim();
        code.getText().clear();
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(code.getWindowToken(), 0);
        run(0, () -> { session.register(pairingCode); return null; });
    }

    @FunctionalInterface private interface Work { Offer execute() throws Failure; }

    private void run(int success, Work work) {
        if (!resumed || busy) return;
        busy = true;
        int ticket = page;
        long window = focus;
        clearCard();
        enroll.setVisibility(View.GONE);
        linked.setVisibility(View.GONE);
        status.setText(R.string.device_busy);
        message.setText("");
        IO.execute(() -> {
            Offer next = null;
            int info = success;
            try {
                next = work.execute();
            } catch (Failure failure) {
                info = failureMessage(failure.code());
            }
            try {
                Status snapshot = session.status();
                if (success == R.string.device_revoked && info != success && !snapshot.linked()
                        && info != R.string.device_auth_error) info = R.string.device_revoke_offline;
                publish(ticket, window, snapshot, info, next);
            } catch (Failure failure) {
                publish(ticket, window, null, failureMessage(failure.code()), null);
            }
        });
    }

    private void publish(int ticket, long window, Status snapshot, int info, Offer next) {
        runOnUiThread(() -> {
            if (!resumed || page != ticket || isFinishing()) return;
            busy = false;
            boolean paired = snapshot != null && snapshot.linked();
            status.setText(paired ? R.string.device_linked : R.string.device_unlinked);
            if (snapshot == null && info == R.string.device_storage_error) status.setText("");
            else (paired ? linked : enroll).setVisibility(View.VISIBLE);
            message.setText(info == 0 ? "" : getString(info));
            if (!paired) return;
            String date = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
                    .withZone(ZoneId.systemDefault()).format(snapshot.expiresAt());
            String phoneId = snapshot.deviceId().substring("android-v1:".length());
            details.setText(getString(R.string.device_details, phoneId.substring(0, 8),
                    snapshot.bindingId().substring(0, 8), date));
            retry.setVisibility(snapshot.pending() ? View.VISIBLE : View.GONE);
            check.setVisibility(snapshot.pending() ? View.GONE : View.VISIBLE);
            rotate.setVisibility(snapshot.pending() ? View.GONE : View.VISIBLE);
            if (snapshot.pending()) message.setText(R.string.device_pending);
            else if (next != null && next.bindingId().equals(snapshot.bindingId())
                    && window == focus && hasWindowFocus()) present(next);
            else if (next != null) dismiss(R.string.device_expired);
        });
    }

    private void present(Offer offer) {
        Duration remaining = Duration.between(Instant.now(), offer.expiresAt());
        long lifetime = remaining.compareTo(Duration.ofMillis(ApprovalStore.TTL_MS)) < 0
                ? remaining.toMillis() : ApprovalStore.TTL_MS;
        if (lifetime <= 0) {
            dismiss(R.string.device_expired);
            return;
        }
        var step = PolicyEngine.batteryShare(LocalTurn.newScope(this), UUID.fromString(offer.actionId()),
                UUID.fromString(offer.bindingId()), UUID.randomUUID());
        long shown = approvals.present(List.of(step));
        preview = new Preview(offer, step, focus, shown + lifetime);
        message.setText("");
        check.setVisibility(View.GONE);
        rotate.setVisibility(View.GONE);
        request.setText(getString(R.string.device_request, offer.bindingId().substring(0, 8),
                offer.actionId().substring(0, 8)));
        card.setVisibility(View.VISIBLE);
        card.postDelayed(expire, lifetime);
    }

    private void clearCard() {
        preview = null;
        approvals.revoke();
        card.removeCallbacks(expire);
        card.setVisibility(View.GONE);
        request.setText("");
    }

    private void dismiss(int reason) {
        clearCard();
        session.cancelOffers();
        check.setVisibility(View.VISIBLE);
        rotate.setVisibility(View.VISIBLE);
        message.setText(reason);
    }

    private void confirm() {
        Preview selected = preview;
        if (!resumed || !hasWindowFocus() || busy || selected == null) return;
        if (!valid(selected) || !approvals.consume(selected.step())) {
            dismiss(R.string.device_expired);
            return;
        }
        run(R.string.device_sent, () -> {
            session.confirm(selected.offer(), () -> readBattery(selected));
            return null;
        });
    }

    private boolean valid(Preview selected) {
        return selected.focus() == focus && SystemClock.elapsedRealtime() < selected.deadline()
                && selected.offer().expiresAt().isAfter(Instant.now());
    }

    private DeviceSession.Battery readBattery(Preview selected) throws Exception {
        if (!valid(selected)) return null;
        JSONObject call = new JSONObject().put(NeronAgentCore.TOOL, NeronCapabilityBroker.DEVICE_BATTERY)
                .put(NeronAgentCore.CALL_ID, selected.step().call().toString());
        JSONObject result = new NeronAgentCore(getApplicationContext()).executeToolCall(call);
        if (!result.getBoolean("ok") || !valid(selected)) return null;
        JSONObject data = result.getJSONObject("data");
        if (!data.getBoolean("present")) return null;
        return new DeviceSession.Battery(data.getInt("level_percent"), data.getBoolean("charging"));
    }

    private static int failureMessage(String code) {
        return switch (code) {
            case DeviceSession.KEY_LOST -> R.string.device_key_lost;
            case DeviceSession.UNAUTHORIZED -> R.string.device_auth_error;
            case DeviceSession.NETWORK -> R.string.device_network_error;
            case DeviceSession.STORAGE -> R.string.device_storage_error;
            case DeviceSession.INVALID_PAIRING -> R.string.device_bad_code;
            case DeviceSession.STALE_OFFER -> R.string.device_expired;
            case DeviceSession.BATTERY_UNAVAILABLE -> R.string.device_battery_error;
            default -> R.string.device_server_error;
        };
    }
}
