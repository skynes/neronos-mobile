package com.f2p.neron.classes.device;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.Toast;
import com.f2p.neron.R;
import java.io.IOException;

public final class DesktopVideoActivity extends Activity implements SurfaceHolder.Callback {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int VIDEO = 12410;
    private static DesktopVideoActivity playing;
    private SurfaceView surface;
    private MediaPlayer player;
    private DesktopVideoSource source;
    private String session;

    static Runnable offer(Context context, String session, long leaseSeconds) {
        Context app = context.getApplicationContext();
        MAIN.post(() -> {
            if (OsWorkerService.videoUrl(app, session) == null) return;
            Intent intent = new Intent(app, DesktopVideoActivity.class).setAction(session);
            var tap = PendingIntent.getActivity(app, VIDEO, intent, PendingIntent.FLAG_IMMUTABLE);
            var notification = new Notification.Builder(app, OsWorkerService.CHANNEL)
                    .setOnlyAlertOnce(true).setTimeoutAfter(leaseSeconds * 1000)
                    .setSmallIcon(android.R.drawable.ic_media_play).setVisibility(Notification.VISIBILITY_SECRET)
                    .setContentTitle(app.getString(R.string.os_desktop_video))
                    .setContentText(app.getString(R.string.os_desktop_play)).setContentIntent(tap).build();
            app.getSystemService(NotificationManager.class).notify(session, VIDEO, notification);
        });
        return () -> MAIN.post(() -> {
            if (playing != null && session.equals(playing.session)) playing.end();
            app.getSystemService(NotificationManager.class).cancel(session, VIDEO);
        });
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        session = getIntent().getAction();
        if (OsWorkerService.videoUrl(this, session) == null) { finish(); return; }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        var layout = new FrameLayout(this);
        surface = new SurfaceView(this);
        surface.getHolder().addCallback(this);
        layout.addView(surface, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        var close = new Button(this);
        close.setText(android.R.string.cancel);
        close.setOnClickListener(view -> end());
        layout.addView(close, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END));
        setContentView(layout);
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        String address = OsWorkerService.videoUrl(this, session);
        if (address == null || isFinishing()) { end(); return; }
        if (playing != null && playing != this) playing.end();
        playing = this;
        try {
            source = new DesktopVideoSource(address);
            player = new MediaPlayer();
            player.setDisplay(holder);
            player.setOnPreparedListener(ready -> {
                if (player != ready) return;
                if (OsWorkerService.videoUrl(this, session) == null) { end(); return; }
                int width = ready.getVideoWidth(), height = ready.getVideoHeight();
                if (width > 0 && height > 0) {
                    float scale = Math.min((float) surface.getWidth() / width, (float) surface.getHeight() / height);
                    surface.setLayoutParams(new FrameLayout.LayoutParams(Math.round(width * scale),
                            Math.round(height * scale), Gravity.CENTER));
                }
                ready.start();
            });
            player.setOnCompletionListener(done -> end());
            player.setOnErrorListener((failed, what, extra) -> { unavailable(); return true; });
            player.setDataSource(source);
            player.prepareAsync();
        } catch (IOException | RuntimeException failure) { unavailable(); }
    }

    private void unavailable() {
        Toast.makeText(this, R.string.os_desktop_error, Toast.LENGTH_SHORT).show();
        end();
    }

    private void end() {
        if (playing == this) playing = null;
        if (source != null) source.release(player);
        source = null;
        player = null;
        if (!isFinishing()) finish();
    }

    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}
    @Override public void surfaceDestroyed(SurfaceHolder holder) { end(); }
    @Override protected void onPause() { end(); super.onPause(); }
}
