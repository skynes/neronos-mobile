package net.skynes.neronos.repair;

final class RepairController {
    static final String SLOT = "neron-repair.lock";
    static final long SIZE = 8L << 30;
    enum Action { ENTER, EXIT, BLOCKED }

    interface Platform {
        boolean running();
        boolean installed();
        boolean enabled();
        boolean ours();
        boolean ownerReady();
        boolean repairCredential();
        boolean guestActive();
        boolean begin();
        boolean allocate();
        boolean close();
        boolean finish();
        void abort();
        boolean enable();
        boolean remove();
        void reboot();
    }

    private final Platform system;
    private Action pending = Action.BLOCKED;

    RepairController(Platform system) {
        this.system = system;
    }

    Action available() {
        if (system.running()) {
            return system.ours() && system.repairCredential() && system.guestActive()
                    ? Action.EXIT : Action.BLOCKED;
        }
        return !system.installed() && !system.enabled() && system.ownerReady()
                ? Action.ENTER : Action.BLOCKED;
    }

    boolean request(Action action) {
        if (pending != Action.BLOCKED || action == Action.BLOCKED || available() != action) return false;
        pending = action;
        return true;
    }

    synchronized boolean confirm(Action action, boolean authenticated) {
        Action expected = pending;
        pending = Action.BLOCKED;
        if (!authenticated || action == Action.BLOCKED || action != expected
                || available() != action || !system.repairCredential()) return false;
        if (action == Action.EXIT) {
            if (!system.running() || !system.ours() || !system.remove()) return false;
        } else {
            if (!system.begin()) return false;
            boolean finished = false;
            try {
                if (!system.allocate() || !system.close() || !system.finish()) return false;
                finished = true;
            } finally {
                if (!finished) system.abort();
            }
            if (system.running() || !system.installed() || !system.ours()
                    || !system.repairCredential() || !system.enable() || !system.enabled()
                    || !system.ours()) return false;
        }
        system.reboot();
        return true;
    }
}
