package net.skynes.neronos.localai;

import android.content.Context;

/** Small non-sensitive preference: only the selected catalog model id is stored. */
public final class LocalModelPreferences {
    private static final String FILE = "local_ai_preferences";
    private static final String SELECTED = "selected_model";

    private LocalModelPreferences() {}

    public static LocalModelSpec selected(Context context) {
        String id = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getString(SELECTED, LocalModelCatalog.QWEN3_06B.id());
        try {
            return LocalModelCatalog.byId(id);
        } catch (IllegalArgumentException unknown) {
            return LocalModelCatalog.QWEN3_06B;
        }
    }

    public static void select(Context context, LocalModelSpec spec) {
        if (!selected(context).equals(spec)) LocalInferenceEngine.invalidateWeights();
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit().putString(SELECTED, spec.id()).apply();
    }
}
