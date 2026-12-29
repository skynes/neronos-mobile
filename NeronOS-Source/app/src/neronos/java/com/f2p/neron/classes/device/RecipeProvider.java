package com.f2p.neron.classes.device;

import android.content.ContentProviderClient;
import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import static com.f2p.neron.classes.device.HandsScenario.status;

final class RecipeProvider {
    static final String PERMISSION = "net.skynes.neronos.permission.REPEAT_RECIPE";
    private static final ThreadPoolExecutor calls = new ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS,
            new SynchronousQueue<>(), task -> new Thread(task, "recipe-provider"));

    record Offer(String reference, String terms, String digest, long amountMinor, String currency, String authorization) {
        JSONObject approval() throws org.json.JSONException {
            var data = new JSONObject().put("reference", reference).put("digest", digest);
            if (amountMinor >= 0) data.put("amountMinor", amountMinor).put("currency", currency);
            if (authorization != null) data.put("authorization", authorization);
            return data;
        }

        String consent() {
            if (amountMinor < 0) return terms;
            int digits = java.util.Currency.getInstance(currency).getDefaultFractionDigits();
            return currency + " " + java.math.BigDecimal.valueOf(amountMinor, digits).toPlainString() + "\n" + terms;
        }
    }

    static boolean declared(Context app, String target) {
        String authority = target + ".neron.recipes";
        var info = app.getPackageManager().resolveContentProvider(authority, 0);
        return info != null && info.exported && info.enabled && target.equals(info.packageName)
                && PERMISSION.equals(info.readPermission) && PERMISSION.equals(info.writePermission);
    }

    private static ContentProviderClient connect(Context app, String target) {
        return declared(app, target) ? app.getContentResolver().acquireUnstableContentProviderClient(target + ".neron.recipes") : null;
    }

    private static <Result> Result bounded(Callable<Result> action, long timeout) throws Exception {
        var task = calls.submit(action);
        try { return task.get(timeout, TimeUnit.MILLISECONDS); }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        } finally { task.cancel(true); }
    }

    private static Offer quote(ContentProviderClient client, String reference, String authorization) throws Exception {
        var reply = client.call(authorization == null ? "recipe.quote.v1" : "recipe.auth.quote.v1", reference, null);
        if (reply == null) return null;
        String id = reply.getString("reference", ""), terms = reply.getString("terms", "");
        if (!id.matches("[A-Za-z0-9_-]{16,128}") || reference != null && !reference.equals(id)
                || !HandsScenario.safe(terms, 512)) return null;
        var digest = MessageDigest.getInstance("SHA-256").digest(terms.getBytes(StandardCharsets.UTF_8));
        long amount = reply.getLong("amountMinor", -1);
        String currency = reply.getString("currency", "");
        if (reply.containsKey("amountMinor") || reply.containsKey("currency")) {
            if (amount < 0 || !currency.matches("[A-Z]{3}") || java.util.Currency.getInstance(currency).getDefaultFractionDigits() < 0)
                return null;
        }
        if (authorization != null && (reply.getInt("neronAuthVersion") != 1
                || reply.getBoolean("noCharge") != (amount < 0))) return null;
        return new Offer(id, terms, HexFormat.of().formatHex(digest), amount, currency, authorization);
    }

    static Offer preview(Context app, String target) {
        return preview(app, target, null);
    }

    static Offer preview(Context app, String target, String authorization) {
        try {
            return bounded(() -> {
                try (var client = connect(app, target)) {
                    return client == null ? null : quote(client, null, authorization);
                }
            }, 1500);
        } catch (Exception unavailable) { return null; }
    }

    static JsonObject repeat(Context app, String target, JSONObject approved, BooleanSupplier live) {
        long deadline = SystemClock.elapsedRealtime() + 4000;
        try {
            return bounded(() -> {
                String authorization = approved.has("authorization") ? approved.getString("authorization") : null;
                if (authorization != null && !authorization.equals(NeronAuth.current(app))) return status("auth_required");
                try (var client = connect(app, target)) {
                    if (client == null || !live.getAsBoolean()) return status("blocked");
                    var current = quote(client, approved.getString("reference"), authorization);
                    if (current == null || !current.digest.equals(approved.getString("digest"))
                            || current.amountMinor != approved.optLong("amountMinor", -1)
                            || !current.currency.equals(approved.optString("currency", ""))) return status("conditions_changed");
                    var request = new Bundle();
                    if (current.amountMinor >= 0) {
                        request.putLong("maxAmountMinor", current.amountMinor);
                        request.putString("currency", current.currency);
                    }
                    String requestId = UUID.randomUUID().toString();
                    request.putString("requestId", requestId);
                    request.putString("expectedSha256", current.digest);
                    request.putLong("deadlineElapsedMs", deadline);
                    if (authorization != null) {
                        if (!authorization.equals(NeronAuth.current(app))) return status("auth_required");
                        request.putBoolean("noCharge", current.amountMinor < 0);
                    }
                    if (!live.getAsBoolean() || Thread.currentThread().isInterrupted()
                            || SystemClock.elapsedRealtime() >= deadline) return status("blocked");
                    var reply = client.call(authorization == null ? "recipe.repeat.v1" : "recipe.auth.repeat.v1", current.reference, request);
                    if (reply == null || !requestId.equals(reply.getString("requestId")) || !live.getAsBoolean())
                        return status("unknown");
                    return switch (reply.getString("status", "")) {
                        case "done" -> status("done");
                        case "conditions_changed" -> status("conditions_changed");
                        case "denied" -> status("denied");
                        default -> status("unknown");
                    };
                }
            }, 4500);
        } catch (java.util.concurrent.RejectedExecutionException busy) { return status("busy"); }
        catch (Exception uncertain) { return status("unknown"); }
    }
}
