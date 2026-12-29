package com.f2p.neron.classes.device;

import android.content.Context;
import android.content.SharedPreferences;

public enum UpdateChannel {
    STABLE("stable"), BETA("beta");

    public final String id;

    UpdateChannel(String id) { this.id = id; }

    private static SharedPreferences store(Context context) {
        return context.getSharedPreferences("neron_update_channel", Context.MODE_PRIVATE);
    }

    public static UpdateChannel current(Context context) {
        return BETA.id.equals(store(context).getString("channel", null)) ? BETA : STABLE;
    }

    static synchronized int bucket(Context context) {
        var preferences = store(context);
        int value = preferences.getInt("rollout_bucket", -1);
        if (value >= 0 && value < 100) return value;
        value = java.util.concurrent.ThreadLocalRandom.current().nextInt(100);
        preferences.edit().putInt("rollout_bucket", value).apply();
        return value;
    }

    public boolean select(Context context) {
        if (!OsRegistrationJob.owner(context)) return false;
        store(context).edit().putString("channel", id).apply();
        return true;
    }

    public static boolean supportsOta(String host) {
        return host != null && host.matches("neronos-husky-(?:dev1[2-9]|dev[2-9][0-9]|dev[1-9][0-9]{2,5}|stable|beta)");
    }
}
