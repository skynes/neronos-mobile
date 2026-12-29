package com.f2p.neron.classes.device;

import android.app.KeyguardManager;
import android.view.Display;
import android.view.WindowManager;
import android.widget.RadioGroup;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import com.f2p.neron.R;

public abstract class AccessActivity extends AppCompatActivity {
    private static volatile int screens;
    private static final java.util.Map<Integer, RemoteAccess.Level> LEVELS = java.util.Map.of(
            R.id.remote_confirm, RemoteAccess.Level.ASK, R.id.remote_basic, RemoteAccess.Level.BASIC,
            R.id.remote_standard, RemoteAccess.Level.STANDARD, R.id.remote_extended, RemoteAccess.Level.EXTENDED,
            R.id.remote_full, RemoteAccess.Level.FULL);

    static boolean reviewing() { return screens != 0; }

    protected final void bindAccess(int layout, int root) {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setHideOverlayWindows(true);
        setContentView(layout);
        findViewById(root).setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        SwitchCompat remote = findViewById(R.id.remote_control);
        remote.setOnClickListener(view -> {
            if (canEditAccess()) RemoteAccess.setEnabled(this, remote.isChecked());
            refreshRemote();
        });
        LEVELS.forEach((id, level) -> findViewById(id).setOnClickListener(view -> {
            if (canEditAccess()) RemoteAccess.setLevel(this, level);
            refreshRemote();
        }));
    }

    protected final boolean canEditAccess() {
        var lock = getSystemService(KeyguardManager.class);
        var display = getWindow().getDecorView().getDisplay();
        return hasWindowFocus() && !isFinishing() && !isDestroyed() && display != null && display.getDisplayId() == Display.DEFAULT_DISPLAY
                && !lock.isKeyguardLocked() && !lock.isDeviceLocked();
    }

    @Override protected void onStart() {
        super.onStart();
        screens++;
        HandsService.reset();
    }

    @Override protected void onStop() {
        screens--;
        super.onStop();
    }

    @Override protected void onResume() {
        super.onResume();
        refreshRemote();
    }

    protected void refreshRemote() {
        boolean allowed = RemoteAccess.enabled(this);
        SwitchCompat remote = findViewById(R.id.remote_control);
        remote.setChecked(allowed);
        var selected = RemoteAccess.level(this);
        RadioGroup modes = findViewById(R.id.remote_modes);
        LEVELS.forEach((id, level) -> { if (level == selected) modes.check(id); });
        for (int index = 0; index < modes.getChildCount(); index++) modes.getChildAt(index).setEnabled(allowed);
        modes.setAlpha(allowed ? 1f : 0.5f);
    }
}
