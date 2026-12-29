package net.skynes.neronos.localai;

import android.content.Context;
import android.os.SystemClock;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

public final class LocalBenchmarkRun {
    private static final String LOGIC = "Evaluate the Boolean expression. Reply 1 for True, 0 for False.";
    private static final String INTENT = "Classify the phone request. Reply 0 for timer, 1 for alarm, 2 for weather, 3 for translation.";
    record Task(String input, int answer) {}
    static final List<Task> LOGIC_TASKS = List.of(
            new Task("True and False", 0), new Task("False or True", 1),
            new Task("not False and True", 1), new Task("not (False or True)", 0),
            new Task("True and not True", 0), new Task("not (False and True)", 1),
            new Task("True or False and False", 1), new Task("(True or False) and False", 0),
            new Task("not (True and not False) or False", 0), new Task("not True or not False", 1),
            new Task("(False or True) and (True or False)", 1), new Task("not False and (False or not True)", 0),
            new Task("not (True or False) and not True", 0), new Task("not (True and False) or not True", 1),
            new Task("(True and False) or not (False or False)", 1), new Task("not (False or not False) or False", 0));
    static final List<Task> INTENT_TASKS = List.of(
            new Task("Разбуди меня завтра в семь утра", 1), new Task("Will it rain in Rome?", 2),
            new Task("Как по-испански «доброе утро»?", 3), new Task("Start a five minute countdown", 0),
            new Task("Какая температура на улице?", 2), new Task("Set my alarm for 6:30 am", 1),
            new Task("Засеки три минуты", 0), new Task("Translate hello into Italian", 3));
    public static final int QUALITY_COUNT = LOGIC_TASKS.size() + INTENT_TASKS.size();
    public static final int STEPS = 1 + LocalBenchmark.RUNS + QUALITY_COUNT;

    public record Result(LocalBenchmark speed, long loadMs, int logic, int intents,
                         LocalBenchmarkTelemetry.Report telemetry, boolean powerChanged, boolean powerSaver,
                         String system) {
        public boolean eligible() {
            return speed.stable() && !powerChanged && !powerSaver && telemetry.before().batteryPercent() >= 0
                    && telemetry.after().batteryPercent() >= 0 && telemetry.before().thermalStatus() >= 0
                    && telemetry.maxThermalStatus() < 2;
        }
    }

    private LocalBenchmarkRun() {}

    public static Result run(Context context, LocalModelSpec spec, BooleanSupplier cancelled, IntConsumer progress)
            throws IOException {
        try (LocalAiRuntime runtime = new LocalAiRuntime(context);
             LocalBenchmarkTelemetry.Sampler sampler = LocalBenchmarkTelemetry.start(context)) {
            LocalInferenceEngine engine = runtime.engine();
            try {
                long start = SystemClock.elapsedRealtime();
                engine.loadForBenchmark(runtime.store(), spec);
                long loadMs = SystemClock.elapsedRealtime() - start;
                List<LocalBenchmark.Sample> samples = new ArrayList<>();
                int logic = 0, intents = 0;
                for (int step = 0; step < STEPS; step++) {
                    if (cancelled.getAsBoolean()) throw new CancellationException();
                    if (sampler.overheated()) throw new IOException("THERMAL");
                    progress.accept(step);
                    if (step <= LocalBenchmark.RUNS) {
                        LocalBenchmark.Sample sample = engine.measure();
                        if (step > 0) samples.add(sample);
                    } else {
                        int index = step - LocalBenchmark.RUNS - 1;
                        boolean expression = index < LOGIC_TASKS.size();
                        Task task = expression ? LOGIC_TASKS.get(index) : INTENT_TASKS.get(index - LOGIC_TASKS.size());
                        int choice = engine.chooseField(expression ? LOGIC : INTENT,
                                task.input() + spec.promptSuffix(), expression ? 1 : 3);
                        if (choice == task.answer()) {
                            if (expression) logic++;
                            else intents++;
                        }
                    }
                }
                LocalBenchmarkTelemetry.Report report = sampler.stop();
                if (sampler.overheated()) throw new IOException("THERMAL");
                return new Result(new LocalBenchmark(samples), loadMs, logic, intents, report,
                        sampler.powerChanged(), sampler.powerSaver(), engine.systemInfo());
            } finally {
                engine.unload();
            }
        }
    }
}
