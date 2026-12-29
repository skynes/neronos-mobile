package net.skynes.neronos;

import android.content.Context;
import android.os.Looper;
import androidx.javascriptengine.IsolateStartupParameters;
import androidx.javascriptengine.JavaScriptSandbox;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static net.skynes.neronos.HomeScenes.*;

final class WidgetProgram {
    static final String OPEN = "<script type='text/neron'>";
    static final String CLOSE = "</script>";
    private static final java.util.concurrent.ScheduledExecutorService WORK = Executors.newSingleThreadScheduledExecutor();
    private static final AtomicInteger pending = new AtomicInteger();
    private static JavaScriptSandbox sandbox;
    private static ScheduledFuture<?> idle;

    record Source(String markup, String body) {}

    static Source split(String html) {
        int start = html.indexOf(OPEN);
        if (start < 0) return new Source(html, "");
        int end = html.indexOf(CLOSE, start + OPEN.length());
        if (end < 0 || !html.substring(end + CLOSE.length()).isBlank()) throw new IllegalArgumentException();
        String body = html.substring(start + OPEN.length(), end);
        String markup = html.substring(0, start);
        if (body.isBlank() || markup.isBlank() || body.contains(OPEN)) throw new IllegalArgumentException();
        return new Source(markup, body);
    }

    static String script(String body, JsonObject state, String event) {
        return "JSON.stringify(((state,event,now)=>{'use strict';\n" + body + "\n})(" + state + ","
                + new JsonPrimitive(event) + "," + System.currentTimeMillis() + "))";
    }

    private static void shutdown() {
        var engine = sandbox;
        sandbox = null;
        if (engine != null) engine.close();
    }

    private static JsonObject run(Context app, String desk, String key, String event, boolean agent, BooleanSupplier allowed) {
        if (!allowed.getAsBoolean()) return result("blocked");
        var book = read(app);
        var layer = layers(book).getAsJsonObject(key);
        if (!desk.equals(active(book)) || !permitted(layer, agent)) return result("blocked");
        String body = split(str(layer, "html", "")).body();
        if (body.isEmpty() || !event.matches("[A-Za-z][A-Za-z0-9_-]{0,31}")) return result("invalid_input");
        var state = layer.has("state") ? layer.getAsJsonObject("state") : new JsonObject();
        if (idle != null) idle.cancel(false);
        try {
            if (!JavaScriptSandbox.isSupported()) return result("unsupported");
            if (sandbox == null) {
                var connect = JavaScriptSandbox.createConnectedInstanceAsync(app);
                try { sandbox = connect.get(4, TimeUnit.SECONDS); }
                catch (TimeoutException slow) {
                    connect.addListener(() -> {
                        try { connect.get().close(); } catch (Exception unavailable) { }
                    }, WORK);
                    return result("timeout");
                }
            }
            if (!sandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE)
                    || !sandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_TERMINATION)
                    || !sandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT))
                return result("unsupported");
            var limits = new IsolateStartupParameters();
            limits.setMaxHeapSizeBytes(8L * 1024 * 1024);
            limits.setMaxEvaluationReturnSizeBytes(16384);
            try (var isolate = sandbox.createIsolate(limits)) {
                String output = isolate.evaluateJavaScriptAsync(script(body, state, event)).get(500, TimeUnit.MILLISECONDS);
                if (output == null || output.length() > 4096) return result("invalid_output");
                return commit(app, desk, key, layer, parse(output), agent, allowed);
            }
        } catch (TimeoutException slow) {
            shutdown();
            return result("timeout");
        } catch (Exception invalid) {
            shutdown();
            return result("program_error");
        } finally {
            if (sandbox != null) idle = WORK.schedule(WidgetProgram::shutdown, 20, TimeUnit.SECONDS);
        }
    }

    private static boolean permitted(JsonObject layer, boolean agent) {
        return layer != null && layer.has("html") && flag(layer, "visible", true)
                && (agent ? !deviceOnly(layer) && !str(layer, "access", "shared").equals("display") : touchable(layer));
    }

    static JsonObject commit(Context app, String desk, String key, JsonObject original, JsonObject patch,
                             boolean agent, BooleanSupplier allowed) {
        synchronized (HomeScenes.class) {
            var book = read(app);
            var current = layers(book).getAsJsonObject(key);
            if (!desk.equals(active(book)) || !original.equals(current)) return result("conflict");
            if (!permitted(current, agent) || !allowed.getAsBoolean()) return result("blocked");
            var request = args("desk", desk);
            request.addProperty("id", key);
            request.addProperty("json", patch.toString());
            var response = agent ? call(app, "nos_home_state_set", request, allowed) : edit(app, "state_set", request);
            if (str(response, "status", "").equals("done")) response.add("changes", patch);
            return response;
        }
    }

    private static JsonObject execute(Context app, String desk, String key, String event, boolean agent, BooleanSupplier allowed) {
        try { return run(app, desk, key, event, agent, allowed); }
        catch (RuntimeException failure) { return result("program_error"); }
        finally { pending.decrementAndGet(); }
    }

    static void tap(Context context, String desk, String key, String event, BooleanSupplier alive, Consumer<String> done) {
        if (pending.incrementAndGet() > 8) {
            pending.decrementAndGet();
            done.accept("busy");
            return;
        }
        var app = context.getApplicationContext();
        WORK.execute(() -> {
            var response = execute(app, desk, key, event, false, alive);
            app.getMainExecutor().execute(() -> {
                if (alive.getAsBoolean()) done.accept(str(response, "status", "program_error"));
            });
        });
    }

    static JsonObject agent(Context context, JsonObject args, BooleanSupplier allowed) {
        if (Looper.myLooper() == Looper.getMainLooper()) return result("busy");
        if (pending.incrementAndGet() > 8) {
            pending.decrementAndGet();
            return result("busy");
        }
        var app = context.getApplicationContext();
        long expires = android.os.SystemClock.elapsedRealtime() + 5500;
        try {
            return WORK.submit(() -> execute(app, str(args, "desk", ""), str(args, "id", ""), str(args, "event", ""),
                    true, () -> android.os.SystemClock.elapsedRealtime() < expires && allowed.getAsBoolean())).get(6, TimeUnit.SECONDS);
        } catch (Exception unavailable) { return result("unknown"); }
    }
}
