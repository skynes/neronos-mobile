package net.skynes.neronos.localai;

import android.content.Context;
import android.content.ComponentCallbacks2;
import android.content.res.Configuration;
import android.system.Os;

import com.f2p.neron.BuildConfig;

import java.io.File;
import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Thin Android API over the optional llama.cpp JNI runtime.
 *
 * The runtime is intentionally opt-in at build time with -PlocalAiRuntime. A
 * normal APK still contains the catalog/store and can install models, but it
 * never loads native inference code accidentally.
 */
public final class LocalInferenceEngine implements AutoCloseable {
    private static final java.util.concurrent.ScheduledExecutorService REAPER = Executors.newSingleThreadScheduledExecutor();
    private static boolean busy, registered;
    private static final long KEEP_MS = TimeUnit.MINUTES.toMillis(65);
    private static long revision, idleRevision, idleUntil;
    private static Weights idle;
    private static ReadOrder readOrder;
    private record ReadOrder(byte[] key, int first) {}
    private static Future<?> expiry;
    private Weights weights;
    private long lease;

    private record Weights(LocalModelSpec model, String path, long device, long inode, long bytes, long seconds, long nanos) {
        static Weights identify(LocalModelSpec model, File file) throws IOException {
            try {
                var stat = Os.stat(file.getAbsolutePath());
                return new Weights(model, file.getAbsolutePath(), stat.st_dev, stat.st_ino, stat.st_size,
                        stat.st_ctim.tv_sec, stat.st_ctim.tv_nsec);
            } catch (android.system.ErrnoException missing) {
                throw new IOException("model unavailable", missing);
            }
        }
    }

    public static synchronized LocalModelSpec parkedModel() {
        return idle != null && idleRevision == revision && android.os.SystemClock.elapsedRealtime() < idleUntil
                ? idle.model() : null;
    }

    private static synchronized void evict(Weights expected) {
        if (expected != null && idle == expected) {
            idle = null;
            readOrder = null;
            nativeShutdown();
        }
    }

    static synchronized void invalidateWeights() {
        revision++;
        if (idle != null) {
            Weights previous = idle;
            REAPER.execute(() -> evict(previous));
        }
    }

    private static void registerPressureListener(Context context) {
        if (registered) return;
        context.registerComponentCallbacks(new ComponentCallbacks2() {
            @Override public void onConfigurationChanged(Configuration config) {}
            @Override public void onLowMemory() { invalidateWeights(); }
            @Override public void onTrimMemory(int level) {
                if (level == TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_RUNNING_CRITICAL
                        || level >= TRIM_MEMORY_MODERATE) invalidateWeights();
            }
        });
        registered = true;
    }
    public enum State { UNINITIALIZED, INITIALIZED, LOADING_MODEL, MODEL_READY, GENERATING, BENCHMARKING, ERROR, CLOSED }

    public interface TokenListener {
        void onToken(String token);
        default void onComplete() {}
        default void onError(Exception error) {}
    }

    private final Context context;
    private boolean nativeInitialized;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "neron-local-ai");
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    });
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private volatile State state = State.UNINITIALIZED;
    private volatile LocalModelSpec loadedModel;
    private Future<?> activeGeneration;

    public LocalInferenceEngine() {
        this(null);
    }

    public LocalInferenceEngine(Context context) {
        this.context = context == null ? null : context.getApplicationContext();
        if (BuildConfig.LOCAL_AI_RUNTIME && this.context == null) {
            throw new IllegalArgumentException("Context is required when local AI is enabled");
        }
        state = State.INITIALIZED;
    }

    public State state() { return state; }
    public LocalModelSpec loadedModel() { return loadedModel; }
    public boolean nativeAvailable() { return BuildConfig.LOCAL_AI_RUNTIME; }

    public String systemInfo() {
        requireNative();
        return nativeSystemInfo();
    }

    public synchronized String benchmark(int promptTokens, int generatedTokens, int parallel,
                                         int repetitions) {
        requireReady();
        validateBenchmark(promptTokens, generatedTokens, parallel, repetitions);
        if (activeGeneration != null && !activeGeneration.isDone()) throw new IllegalStateException("engine busy");
        state = State.BENCHMARKING;
        try {
            return nativeBenchModel(promptTokens, generatedTokens, parallel, repetitions, null);
        } finally {
            if (state != State.CLOSED) state = State.MODEL_READY;
        }
    }

    /** Runs the native benchmark on the same serialized worker as generation. */
    public synchronized Future<?> benchmarkAsync(int promptTokens, int generatedTokens, int parallel,
                                                  int repetitions, java.util.function.Consumer<String> onComplete,
                                                  java.util.function.Consumer<Exception> onError) {
        requireReady();
        validateBenchmark(promptTokens, generatedTokens, parallel, repetitions);
        if (onComplete == null || onError == null) throw new NullPointerException("benchmark listener");
        if (activeGeneration != null && !activeGeneration.isDone()) throw new IllegalStateException("engine busy");
        activeGeneration = executor.submit(() -> {
            state = State.BENCHMARKING;
            try {
                String result = nativeBenchModel(promptTokens, generatedTokens, parallel, repetitions, null);
                if (state != State.CLOSED) state = State.MODEL_READY;
                onComplete.accept(result);
            } catch (Exception error) {
                if (state != State.CLOSED) state = State.ERROR;
                onError.accept(error);
            }
        });
        return activeGeneration;
    }

    synchronized void loadForBenchmark(LocalModelStore store, LocalModelSpec spec) throws IOException {
        requireNative();
        if (state != State.INITIALIZED) throw new IllegalStateException("engine busy");
        if (weights != null) {
            nativeUnload();
            weights = null;
        }
        load(store, spec, false);
    }

    synchronized LocalBenchmark.Sample measure() {
        requireReady();
        if (activeGeneration != null && !activeGeneration.isDone()) throw new IllegalStateException("engine busy");
        state = State.BENCHMARKING;
        try {
            long[] values = new long[3];
            nativeBenchModel(LocalBenchmark.PP, LocalBenchmark.TG, 1, 1, values);
            return new LocalBenchmark.Sample(values[0], values[1], Math.toIntExact(values[2]));
        } finally {
            state = State.MODEL_READY;
        }
    }

    private static void validateBenchmark(int promptTokens, int generatedTokens, int parallel, int repetitions) {
        if (promptTokens < 1 || generatedTokens < 1 || parallel < 1 || repetitions < 1) {
            throw new IllegalArgumentException("benchmark parameters must be positive");
        }
        if (promptTokens > 512 || generatedTokens > 512 || parallel > 8 || repetitions > 10) {
            throw new IllegalArgumentException("benchmark parameters exceed safe limits");
        }
    }

    public void load(LocalModelStore store, LocalModelSpec spec) throws IOException {
        load(store, spec, false);
    }

    public synchronized void load(LocalModelStore store, LocalModelSpec spec, boolean shortJob) throws IOException {
        requireNative();
        android.os.Trace.beginSection("Neron.AI.load");
        try {
            loadModel(store, spec, shortJob);
        } finally {
            android.os.Trace.endSection();
        }
    }

    private void loadModel(LocalModelStore store, LocalModelSpec spec, boolean shortJob) throws IOException {
        Objects.requireNonNull(store, "store");
        Objects.requireNonNull(spec, "spec");
        if (state == State.GENERATING || state == State.LOADING_MODEL) throw new IllegalStateException("engine busy");
        File file = store.modelFile(spec);
        Weights requested = Weights.identify(spec, file);
        boolean warm = requested.equals(weights) && loadedModel == null && state == State.INITIALIZED;
        if (!warm) {
            readOrder = null;
            if (weights != null || state == State.ERROR) nativeUnload();
            weights = null;
            loadedModel = null;
            state = State.INITIALIZED;
            store.verifyInstalled(spec);
        }
        LocalResourceGuard.Check resources = LocalResourceGuard.check(context, spec);
        if (!resources.allowed()) {
            state = State.ERROR;
            throw new IOException("local model load blocked: " + resources.reason());
        }
        state = State.LOADING_MODEL;
        if ((!warm && nativeLoad(file.getAbsolutePath(), shortJob) != 0) || nativePrepare() != 0
                || !requested.equals(Weights.identify(spec, file))) {
            state = State.ERROR;
            throw new IOException("failed to load local model: " + spec.id());
        }
        weights = requested;
        loadedModel = spec;
        android.util.Log.i("NeronWeights", warm ? "reuse" : "cold");
        state = State.MODEL_READY;
    }

    public synchronized void setSystemPrompt(String prompt) {
        requireReady();
        if (prompt == null || prompt.isBlank()) throw new IllegalArgumentException("system prompt is empty");
        if (nativeProcessSystemPrompt(prompt) != 0) {
            state = State.ERROR;
            throw new IllegalStateException("failed to process system prompt");
        }
    }

    /** Runs generation on the engine's single worker and streams UTF-8-safe chunks. */
    public synchronized Future<?> generateAsync(String prompt, int maxTokens, TokenListener listener) {
        requireReady();
        if (prompt == null || prompt.isBlank()) throw new IllegalArgumentException("prompt is empty");
        if (maxTokens < 1 || maxTokens > 4096) throw new IllegalArgumentException("maxTokens must be 1..4096");
        if (listener == null) throw new NullPointerException("listener");
        if (activeGeneration != null && !activeGeneration.isDone()) throw new IllegalStateException("generation busy");
        cancelled.set(false);
        activeGeneration = executor.submit(() -> {
            state = State.GENERATING;
            android.os.Trace.beginSection("Neron.AI.generate");
            try {
                if (cancelled.get()) throw new CancellationException("generation cancelled");
                if (nativeProcessUserPrompt(prompt, maxTokens, true) != 0) throw new IllegalStateException("failed to process prompt");
                String token;
                while (!cancelled.get() && (token = nativeGenerateNextToken()) != null) {
                    if (!token.isEmpty()) listener.onToken(token);
                }
                if (cancelled.get()) throw new CancellationException("generation cancelled");
                if (state != State.CLOSED) state = State.MODEL_READY;
                listener.onComplete();
            } catch (Exception error) {
                if (state != State.CLOSED) state = error instanceof CancellationException
                        ? State.MODEL_READY : State.ERROR;
                listener.onError(error);
            } finally {
                android.os.Trace.endSection();
            }
        });
        return activeGeneration;
    }

    public synchronized int chooseField(String system, String prompt, int count) {
        if (count < 1 || count > 8 || prompt.isBlank()) throw new IllegalArgumentException();
        if (activeGeneration != null && !activeGeneration.isDone()) throw new IllegalStateException("engine busy");
        setSystemPrompt(system);
        if (nativeProcessUserPrompt(prompt, 1, false) != 0) throw new IllegalStateException("field prompt failed");
        int choice = nativeField(count);
        if (choice < 0 || choice > count) throw new IllegalStateException("field grammar failed");
        return choice;
    }

    public synchronized int chooseReadOrder(String prompt) {
        requireReady();
        if (activeGeneration != null && !activeGeneration.isDone()) throw new IllegalStateException("engine busy");
        byte[] key;
        try {
            key = java.security.MessageDigest.getInstance("SHA-256").digest(prompt.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.security.NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
        if (readOrder != null && java.util.Arrays.equals(key, readOrder.key())) return readOrder.first();
        int first = choose("Tool?", prompt, 2, false);
        readOrder = new ReadOrder(key, first);
        return first;
    }

    public synchronized int choose(String system, String prompt, int count, boolean allowStop) {
        if (count < 1 || count > 3 || prompt.isBlank()) throw new IllegalArgumentException();
        if (activeGeneration != null && !activeGeneration.isDone()) throw new IllegalStateException("engine busy");
        requireReady();
        int choice = nativeChoose(system + "\n" + prompt + "\nNext tool:", count, allowStop);
        if (choice < (allowStop ? 0 : 1) || choice > count) throw new IllegalStateException("grammar failed");
        return choice;
    }

    public String generateBlocking(String prompt, int maxTokens) throws Exception {
        return generateBlocking(prompt, maxTokens, () -> {});
    }

    public String generateBlocking(String prompt, int maxTokens, Runnable firstToken) throws Exception {
        StringBuilder answer = new StringBuilder();
        java.util.concurrent.atomic.AtomicReference<Exception> failure = new java.util.concurrent.atomic.AtomicReference<>();
        Future<?> future = generateAsync(prompt, maxTokens, new TokenListener() {
            @Override public void onToken(String token) {
                if (answer.length() == 0) firstToken.run();
                answer.append(token);
            }
            @Override public void onError(Exception error) { failure.set(error); }
        });
        try {
            future.get();
        } catch (InterruptedException interrupted) {
            cancel();
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (java.util.concurrent.CancellationException cancelled) {
            throw new IOException("local generation cancelled", cancelled);
        }
        if (failure.get() != null) throw failure.get();
        return answer.toString().trim();
    }

    public synchronized void cancel() {
        cancelled.set(true);
    }

    public synchronized void unload() {
        release(false);
    }

    public synchronized void park() {
        release(true);
    }

    private void release(boolean keep) {
        cancel();
        if (!BuildConfig.LOCAL_AI_RUNTIME || !nativeInitialized) return;
        awaitGeneration();
        synchronized (LocalInferenceEngine.class) {
            if (keep && weights != null && state == State.MODEL_READY && lease == revision) {
                nativePark();
                Weights saved = idle = weights;
                idleRevision = revision;
                idleUntil = android.os.SystemClock.elapsedRealtime() + KEEP_MS;
                expiry = REAPER.schedule(() -> evict(saved), KEEP_MS, TimeUnit.MILLISECONDS);
            } else {
                readOrder = null;
                nativeShutdown();
            }
            busy = false;
        }
        nativeInitialized = false;
        weights = null;
        loadedModel = null;
        state = State.INITIALIZED;
    }

    @Override public synchronized void close() {
        if (state == State.CLOSED) return;
        release(true);
        state = State.CLOSED;
        executor.shutdownNow();
    }

    private void awaitGeneration() {
        Future<?> generation = activeGeneration;
        if (generation == null) return;
        boolean interrupted = false;
        while (!generation.isDone()) {
            try {
                generation.get();
            } catch (InterruptedException ignored) {
                interrupted = true;
            } catch (ExecutionException | CancellationException ignored) {
                break;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    private synchronized void requireNative() {
        if (state == State.CLOSED) throw new IllegalStateException("engine closed");
        if (!BuildConfig.LOCAL_AI_RUNTIME) {
            throw new IllegalStateException("local AI native runtime is not included; build with -PlocalAiRuntime");
        }
        if (!nativeInitialized) {
            synchronized (LocalInferenceEngine.class) {
                if (busy) throw new IllegalStateException("engine busy");
                registerPressureListener(context);
                if (expiry != null) expiry.cancel(false);
                if (idle != null && (idleRevision != revision || android.os.SystemClock.elapsedRealtime() >= idleUntil)) evict(idle);
                if (idle == null) {
                    System.loadLibrary("neron-local-ai");
                    nativeInit(context.getApplicationInfo().nativeLibraryDir);
                }
                weights = idle;
                idle = null;
                lease = revision;
                busy = true;
                nativeInitialized = true;
            }
        }
    }

    private void requireReady() {
        requireNative();
        if (state != State.MODEL_READY) throw new IllegalStateException("model is not ready: " + state);
    }

    private native void nativeInit(String nativeLibDir);
    private native int nativeLoad(String modelPath, boolean shortJob);
    private native int nativePrepare();
    private native String nativeSystemInfo();
    private native String nativeBenchModel(int promptTokens, int generatedTokens, int parallel, int repetitions, long[] timings);
    private native int nativeProcessSystemPrompt(String prompt);
    private native int nativeProcessUserPrompt(String prompt, int maxTokens, boolean allowTrim);
    private native int nativeField(int count);
    private native int nativeChoose(String prompt, int count, boolean allowStop);
    private native String nativeGenerateNextToken();
    private native void nativeUnload();
    private native void nativePark();
    private static native void nativeShutdown();
}


