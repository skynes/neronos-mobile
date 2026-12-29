package net.skynes.neronos.localai;

import java.util.List;

/** First local LLM catalog. We ship metadata, not multi-hundred-MiB weights in the APK. */
public final class LocalModelCatalog {
    public static final LocalModelSpec QWEN3_06B = new LocalModelSpec(
            "qwen3-0.6b-q4_k_m",
            "Qwen3 0.6B Instruct (Q4_K_M)",
            "Qwen3-0.6B-Q4_K_M.gguf",
            "https://huggingface.co/second-state/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q4_K_M.gguf",
            484_219_552L,
            "dd6df9d5627007fa6e29cf2fff3464b1ab01a789fa8220c61ff5f3cf4989ce0e",
            4,
            2_048,
            false);

    public static final LocalModelSpec QWEN25_15B = new LocalModelSpec(
            "qwen2.5-1.5b-instruct-q4_k_m",
            "Qwen2.5 1.5B Instruct (Q4_K_M)",
            "qwen2.5-1.5b-instruct-q4_k_m.gguf",
            "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
            1_117_320_736L,
            "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e",
            6,
            2_048,
            false);

    public static final LocalModelSpec QWEN3_17B = new LocalModelSpec(
            "qwen3-1.7b-q4_k_m",
            "Qwen3 1.7B (Q4_K_M)",
            "Qwen3-1.7B-Q4_K_M.gguf",
            "https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/resolve/d7f544eead698dbd1f15126ef60b45a1e1933222/Qwen3-1.7B-Q4_K_M.gguf",
            1_107_409_472L,
            "b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897",
            8,
            2_048,
            false);

    private static final List<LocalModelSpec> ALL = List.of(QWEN3_06B, QWEN25_15B, QWEN3_17B);

    private LocalModelCatalog() {}

    public static List<LocalModelSpec> all() { return ALL; }

    public static LocalModelSpec byId(String id) {
        for (LocalModelSpec spec : ALL) if (spec.id().equals(id)) return spec;
        throw new IllegalArgumentException("unknown local model: " + id);
    }
}
