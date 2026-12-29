package net.skynes.neronos.localai;

import java.util.List;

/** Immutable metadata for a downloadable, verified local GGUF model. */
public record LocalModelSpec(
        String id,
        String displayName,
        String fileName,
        String downloadUrl,
        long sizeBytes,
        String sha256,
        int minRamGb,
        int contextTokens,
        boolean thinkingEnabledByDefault) {
    public LocalModelSpec {
        if (id == null || id.isBlank() || displayName == null || displayName.isBlank()
                || fileName == null || fileName.isBlank() || downloadUrl == null
                || !downloadUrl.startsWith("https://") || sizeBytes <= 0
                || sha256 == null || !sha256.matches("[0-9a-fA-F]{64}")
                || minRamGb <= 0 || contextTokens <= 0) {
            throw new IllegalArgumentException("invalid local model metadata");
        }
    }

    public String sha256Lower() { return sha256.toLowerCase(java.util.Locale.ROOT); }
    public String promptSuffix() {
        return !thinkingEnabledByDefault && id.startsWith("qwen3-") ? " /no_think" : "";
    }
}

