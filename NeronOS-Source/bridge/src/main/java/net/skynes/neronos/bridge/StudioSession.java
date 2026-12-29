package net.skynes.neronos.bridge;

import java.util.Objects;

public final class StudioSession {
    public record Scope(String owner, String device, String chatGrant, int userId, int callerUid,
                        String project, long revision) {
        public Scope {
            if (owner.isBlank() || device.isBlank() || !digest(chatGrant) || userId < 0 || callerUid <= 0
                    || !project.matches("[0-9a-f]{16}") || revision < 1) throw new IllegalArgumentException();
        }
    }

    public record Artifact(String packageName, long version, String signer, String sha256) {}
    public record Window(int display, int task, int appUid, Artifact installed) {}
    public record State(Scope scope, boolean unlocked, boolean fullAccess, long elapsedMs) {}

    private final Scope scope;
    private final Artifact approved;
    private final long started;
    private long last;
    private Window window;
    private boolean stopped, shared, installAttempted;

    private static boolean digest(String value) { return value != null && value.matches("[0-9a-f]{64}"); }

    public StudioSession(Scope scope, Artifact approved, long elapsedMs) {
        this.scope = Objects.requireNonNull(scope);
        this.approved = Objects.requireNonNull(approved);
        if (elapsedMs < 0 || !("net.skynes.workshop.p" + scope.project()).equals(approved.packageName())
                || scope.revision() != approved.version() || !digest(approved.signer()) || !digest(approved.sha256())) {
            throw new IllegalArgumentException();
        }
        started = last = elapsedMs;
    }

    public synchronized void stop() { stopped = true; window = null; }

    private boolean valid(State state) {
        if (stopped) return false;
        if (state == null || !scope.equals(state.scope()) || !state.unlocked() || !state.fullAccess()
                || state.elapsedMs() < last || state.elapsedMs() - started >= 900_000) {
            stop();
            return false;
        }
        last = state.elapsedMs();
        return true;
    }

    public synchronized boolean consumeInstall(State state, Artifact inspected, Artifact current,
                                                boolean hasInstallPermission, String level, boolean delegated) {
        if (!valid(state) || installAttempted || window != null) return false;
        installAttempted = true;
        return ApkPolicy.permits(hasInstallPermission, level, delegated, true) && approved.equals(inspected)
                && (current == null || approved.packageName().equals(current.packageName())
                && approved.signer().equals(current.signer()) && current.version() > 0
                && current.version() < approved.version());
    }

    private boolean matches(State state, Window observed, boolean brokerOwned) {
        if (!valid(state)) return false;
        if (!brokerOwned || observed == null || observed.display() <= 0 || observed.task() < 0
                || observed.appUid() <= 0 || observed.appUid() == scope.callerUid()
                || !approved.equals(observed.installed()) || window != null && !window.equals(observed)) {
            stop();
            return false;
        }
        return true;
    }

    public synchronized boolean attach(State state, Window observed, boolean brokerOwned) {
        if (!matches(state, observed, brokerOwned) || window != null) return false;
        window = observed;
        return true;
    }

    public synchronized boolean ownerControl(State state, Window observed, boolean brokerOwned, boolean take) {
        if (window == null || !matches(state, observed, brokerOwned)) return false;
        shared = take;
        return true;
    }

    public synchronized boolean allowAgent(State state, Window observed, boolean brokerOwned) {
        return window != null && matches(state, observed, brokerOwned) && !shared;
    }

    public static String buildPreflight(String profile, boolean trustedImage, int vmFlags,
                                        PhoneRuntimeBudget.Snapshot resources) {
        if (!"studio-build-v1".equals(profile) || !trustedImage) return "profile";
        if (!PhoneVmCapabilities.hasCustomLinuxPrerequisites(vmFlags)) return "vm";
        return PhoneRuntimeBudget.reason(resources, 1);
    }
}
