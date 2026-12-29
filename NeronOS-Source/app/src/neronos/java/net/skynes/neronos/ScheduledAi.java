package net.skynes.neronos;

import android.content.Context;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import net.skynes.neronos.localai.LocalAiRuntime;
import net.skynes.neronos.localai.LocalModelPreferences;

public final class ScheduledAi {
    static final String SYSTEM = "Answer briefly in the user's language. Text only. No tools, device access or actions.";

    public static boolean matches(String action) {
        return action.startsWith("ai_local:") || action.startsWith("ai_cloud_free:")
                || action.startsWith("agent_local:") || action.startsWith("agent_cloud_free:");
    }

    public static boolean valid(String action) {
        if (action.startsWith("agent_")) return ScheduledAgent.parse(action) != null;
        return matches(action) && validPrompt(action.substring(action.indexOf(':') + 1));
    }

    static boolean validPrompt(String prompt) {
        return !prompt.isBlank() && prompt.length() <= 320 && !prompt.contains("://")
                && !prompt.contains("sk-neron-") && !prompt.stripLeading().startsWith("{")
                && prompt.chars().noneMatch(Character::isISOControl);
    }

    public interface Tool { String call(String name, BooleanSupplier allowed); }

    public static Context metricContext(Context app, String action) {
        var agent = ScheduledAgent.parse(action);
        return agent == null ? app : ReplyLanguage.context(app, agent.goal());
    }

    public static String run(Context app, String action, BooleanSupplier allowed, Tool tool) {
        if (!valid(action)) return "invalid_action";
        String prompt = action.substring(action.indexOf(':') + 1);
        var agent = ScheduledAgent.parse(action);
        long start = System.nanoTime();
        BooleanSupplier active = () -> !expired(start) && allowed.getAsBoolean();
        BooleanSupplier reserve = () -> !BackgroundRuleApi.defer(app) && BackgroundRuleApi.reserve(app);
        if (action.startsWith("ai_cloud_free:") || action.startsWith("agent_cloud_free:")) {
            var call = new AgentChat.CloudCall(true);
            return generate(allowed, call::cancel, () -> agent == null ? call.scheduled(SYSTEM + ReplyLanguage.instruction(prompt), prompt)
                    : agent.run(call::scheduled, tool, active, reserve));
        }
        var model = LocalModelPreferences.selected(app);
        try (var runtime = new LocalAiRuntime(app)) {
            if (!runtime.store().isInstalled(model)) return "model_missing";
            if (!runtime.engine().nativeAvailable()) return "runtime_missing";
            try (var boost = InferenceBoost.acquire(app)) {
                return generate(allowed, runtime.engine()::cancel, () -> {
                    runtime.engine().load(runtime.store(), model, agent != null);
                    long ready = System.nanoTime();
                    if (!active.getAsBoolean()) return "";
                    String suffix = model.promptSuffix();
                    if (agent != null) return agent.run((system, text) -> {
                        runtime.engine().setSystemPrompt(system);
                        return runtime.engine().generateBlocking(text + suffix, 64);
                    }, (text, count, stop) -> {
                        long before = System.nanoTime();
                        int selected = count == 2 && !stop && agent.reusableReadOrder()
                                ? runtime.engine().chooseReadOrder(text)
                                : runtime.engine().choose("Select next tool by number.", text, count, stop);
                        android.util.Log.i("NeronJobTime", "prepare_ms=" + (ready - start) / 1_000_000
                                + " choice_ms=" + (System.nanoTime() - before) / 1_000_000);
                        return selected;
                    }, tool, active, reserve);
                    runtime.engine().setSystemPrompt(SYSTEM + ReplyLanguage.instruction(prompt));
                    return AgentChat.visibleReply(runtime.engine().generateBlocking(prompt + suffix, 256));
                });
            }
        }
    }

    static String generate(BooleanSupplier allowed, Runnable cancel, java.util.concurrent.Callable<String> ask) {
        var timer = Executors.newSingleThreadScheduledExecutor();
        Thread worker = Thread.currentThread();
        long start = System.nanoTime();
        try {
            if (!allowed.getAsBoolean()) return "cancelled";
            timer.scheduleAtFixedRate(() -> {
                if (worker.isInterrupted() || !allowed.getAsBoolean() || expired(start)) cancel.run();
            }, 1, 1, TimeUnit.SECONDS);
            String answer = ask.call().strip();
            if (!allowed.getAsBoolean()) return "cancelled";
            if (expired(start)) return "timeout";
            if (answer.isEmpty()) return "empty_answer";
            return "answer: " + (answer.codePointCount(0, answer.length()) <= 1600 ? answer
                    : answer.substring(0, answer.offsetByCodePoints(0, 1600)) + "…");
        } catch (InterruptedException interrupted) {
            worker.interrupt();
            return "cancelled";
        } catch (Exception failure) {
            if (!allowed.getAsBoolean()) return "cancelled";
            if (expired(start) || failure instanceof java.net.SocketTimeoutException) return "timeout";
            return "engine busy".equals(failure.getMessage()) ? "model_busy" : "generation_failed";
        } finally {
            timer.shutdownNow();
        }
    }

    private static boolean expired(long start) {
        return System.nanoTime() - start >= TimeUnit.SECONDS.toNanos(150);
    }
}
