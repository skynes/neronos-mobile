package net.skynes.neronos.bridge;

/** Policy for non-destructive start/stop requests, separate from APK/root authority. */
public final class AppLifecyclePolicy {
    private AppLifecyclePolicy() {}

    public static boolean automatic(String level, boolean delegated, boolean grant) {
        return delegated && grant && "Full".equals(level);
    }
}
