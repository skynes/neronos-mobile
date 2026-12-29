package net.skynes.neronos.bridge;

public final class ApkPolicy {
    private ApkPolicy() {}

    public static boolean permits(boolean available, String level, boolean delegated, boolean automatic) {
        return available && (!automatic || delegated && "Full".equals(level));
    }
}
