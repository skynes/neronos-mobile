package net.skynes.neronos;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Applies an explicit owner decision to a background execution checkpoint. */
public final class BackgroundRecoveryReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String id = intent == null ? null : intent.getStringExtra("id");
        String raw = intent == null ? null : intent.getStringExtra("resolution");
        if (id == null || raw == null) return;
        try {
            BackgroundRuleExecutor.resolve(context, id, BackgroundRuleExecutor.Resolution.valueOf(raw));
        } catch (IllegalArgumentException ignored) {
            // Notification actions are untrusted input; invalid decisions are ignored.
        }
    }
}
