package com.f2p.neron.classes.device;

import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import com.google.gson.JsonObject;
import java.util.Set;
import java.util.function.BooleanSupplier;

final class CastAudio {
    private static final String PACKAGE = "net.skynes.neronos.cast";
    private static final String AUTHORITY = PACKAGE + ".control";
    private static final Set<String> ACTIONS = Set.of("status", "start", "pause", "stop");
    private static final Set<String> STATES = Set.of("ready", "capturing", "stopped", "consent_required", "unavailable", "blocked");

    static JsonObject call(Context app, JsonObject args, BooleanSupplier active) {
        String grant = RemoteAccess.fullGrant(app);
        var action = args.get("action");
        if (grant == null || !active.getAsBoolean() || args.size() != 1 || action == null || !action.isJsonPrimitive()
                || !action.getAsJsonPrimitive().isString() || !ACTIONS.contains(action.getAsString())) return state("blocked");
        try {
            var packages = app.getPackageManager();
            var provider = packages.resolveContentProvider(AUTHORITY, 0);
            if (provider == null || !PACKAGE.equals(provider.packageName)
                    || packages.checkSignatures(app.getPackageName(), PACKAGE) != PackageManager.SIGNATURE_MATCH) return state("unavailable");
            try (var control = app.getContentResolver().acquireContentProviderClient(Uri.parse("content://" + AUTHORITY))) {
                if (control == null) return state("unavailable");
                if (!active.getAsBoolean() || !grant.equals(RemoteAccess.fullGrant(app))) return state("blocked");
                var reply = control.call(action.getAsString(), null, null);
                if (!active.getAsBoolean() || !grant.equals(RemoteAccess.fullGrant(app))) {
                    if (action.getAsString().equals("start")) control.call("stop", null, null);
                    return state("blocked");
                }
                String result = reply == null ? "unknown" : reply.getString("state", "unknown");
                return state(STATES.contains(result) ? result : "unknown");
            }
        } catch (android.os.RemoteException | RuntimeException unavailable) { return state("unknown"); }
    }

    private static JsonObject state(String value) {
        var result = new JsonObject();
        result.addProperty("status", value);
        return result;
    }
}
