package com.f2p.neron.classes.device;

import android.app.Activity;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.f2p.neron.R;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

public final class RecipeHandoff extends Activity {
    record Request(String key, String screen, BooleanSupplier valid, Runnable transferred) {}
    private record Ticket(Request request, String token, long expires, BooleanSupplier take, Runnable close) {}
    private static final AtomicReference<Ticket> pending = new AtomicReference<>();
    private static final int NOTICE = 64203;
    private static final long TIMEOUT = 60000;
    private Ticket ticket;

    static boolean busy() { return pending.get() != null; }

    static boolean offer(Context app, String channel, Request request, BooleanSupplier take, Runnable close) {
        String token = UUID.randomUUID().toString();
        var manager = app.getSystemService(NotificationManager.class);
        var intent = new Intent(app, RecipeHandoff.class).setAction(token).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        var open = PendingIntent.getActivity(app, NOTICE, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
        var next = new Ticket(request, token, SystemClock.elapsedRealtime() + TIMEOUT, take, () -> {
            close.run();
            open.cancel();
            manager.cancel(token, NOTICE);
        });
        if (!pending.compareAndSet(null, next)) { open.cancel(); return false; }
        try {
            manager.notify(token, NOTICE, new Notification.Builder(app, channel)
                    .setSmallIcon(android.R.drawable.ic_dialog_info).setVisibility(Notification.VISIBILITY_SECRET)
                    .setContentTitle(app.getString(R.string.hands_take_title)).setContentIntent(open)
                    .setTimeoutAfter(TIMEOUT).setOngoing(true).build());
            if (request.valid.getAsBoolean() && pending.get() == next) {
                new Handler(Looper.getMainLooper()).postDelayed(() -> release(next), TIMEOUT);
                return true;
            }
        } catch (RuntimeException unavailable) { release(next); return false; }
        release(next);
        manager.cancel(token, NOTICE);
        return false;
    }

    private static void release(Ticket expected) {
        if (expected != null && pending.compareAndSet(expected, null)) expected.close.run();
    }

    static void cancel(String key) {
        var current = pending.get();
        if (current != null && (key == null || current.request.key.equals(key))) release(current);
    }

    private boolean ready() {
        var lock = getSystemService(KeyguardManager.class);
        return ticket != null && pending.get() == ticket && SystemClock.elapsedRealtime() < ticket.expires
                && !lock.isKeyguardLocked() && !lock.isDeviceLocked() && ticket.request.valid.getAsBoolean();
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setHideOverlayWindows(true);
        var current = pending.get();
        if (current == null || !current.token.equals(getIntent().getAction())) { finish(); return; }
        ticket = current;
        if (!ready()) { finish(); return; }
        var layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(20 * getResources().getDisplayMetrics().density);
        layout.setPadding(padding, padding, padding, padding);
        var message = new TextView(this);
        message.setText(R.string.hands_take_prompt);
        layout.addView(message);
        var take = new Button(this);
        take.setText(R.string.hands_take_button);
        take.setFilterTouchesWhenObscured(true);
        take.setOnClickListener(view -> {
            synchronized (RemoteAccess.class) {
                if (hasWindowFocus() && ready() && ticket.take.getAsBoolean()) ticket.request.transferred.run();
            }
            release(ticket);
            finish();
        });
        layout.addView(take);
        var cancel = new Button(this);
        cancel.setText(android.R.string.cancel);
        cancel.setOnClickListener(view -> finish());
        layout.addView(cancel);
        setContentView(layout);
        layout.postDelayed(this::finish, Math.max(0, ticket.expires - SystemClock.elapsedRealtime()));
    }

    @Override protected void onDestroy() {
        if (!isChangingConfigurations()) release(ticket);
        super.onDestroy();
    }
}
