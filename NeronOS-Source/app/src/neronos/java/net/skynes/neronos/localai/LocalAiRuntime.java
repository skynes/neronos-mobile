package net.skynes.neronos.localai;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.Future;

/** NeronOS facade used by the future local fallback/router. */
public final class LocalAiRuntime implements AutoCloseable {
    private final LocalModelStore store;
    private final LocalInferenceEngine engine;

    public LocalAiRuntime(Context context) {
        store = new LocalModelStore(context);
        engine = new LocalInferenceEngine(context);
    }

    public List<LocalModelSpec> models() { return LocalModelCatalog.all(); }
    public LocalModelStore store() { return store; }
    public LocalInferenceEngine engine() { return engine; }

    public File install(LocalModelSpec spec, LocalModelStore.Progress progress) throws IOException {
        return store.install(spec, progress);
    }

    public void load(LocalModelSpec spec) throws IOException {
        engine.load(store, spec);
    }

    @Override public void close() { engine.close(); }
}
