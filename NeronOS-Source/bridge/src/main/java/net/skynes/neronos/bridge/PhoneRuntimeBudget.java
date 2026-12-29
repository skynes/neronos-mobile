package net.skynes.neronos.bridge;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Fixed-profile QA accounting, not AVF authority or physical memory allocation. */
public final class PhoneRuntimeBudget {
    public record Snapshot(int cpus, long availableMiB, long thresholdMiB, long diskMiB,
                           int battery, boolean charging, int thermal, boolean lowMemory, boolean powerSave) {}
    public static final int MEMORY_MIB = 1536, DISK_MIB = 512;
    private final Map<RuntimeCommand.Scope, Ticket> active = new HashMap<>();

    public static String reason(Snapshot s, int count) {
        if (s == null || count < 1 || count > 2 || s.cpus() <= 0 || s.availableMiB() < 0
                || s.thresholdMiB() < 0 || s.diskMiB() < 0 || s.battery() < 0 || s.battery() > 100
                || s.thermal() < 0 || s.thermal() > 6) return "unknown";
        if (s.powerSave()) return "power_save";
        if (s.thermal() >= 2) return "thermal";
        if (s.battery() < 15 || (!s.charging() && s.battery() < 30)) return "battery";
        if (s.cpus() < count + 1) return "cpu";
        if (s.lowMemory() || s.availableMiB() - Math.max(1024L, s.thresholdMiB()) < count * MEMORY_MIB) return "memory";
        if (s.diskMiB() - 1024 < count * DISK_MIB) return "disk";
        return "fits";
    }

    /** One broker instance per device. Caller supplies an already authorized, local scope. */
    public synchronized Ticket reserve(RuntimeCommand.Scope scope, Snapshot snapshot) {
        Objects.requireNonNull(scope);
        for (var existing : active.keySet()) {
            if (existing.owner().equals(scope.owner())) {
                throw new IllegalStateException(existing.agent().equals(scope.agent()) ? "agent_quota" : "owner_quota");
            }
        }
        if (active.size() >= 2) throw new IllegalStateException("device_quota");
        String result = reason(snapshot, active.size() + 1);
        if (!result.equals("fits")) throw new IllegalStateException(result);
        Ticket ticket = new Ticket(scope);
        active.put(scope, ticket);
        return ticket;
    }

    public final class Ticket implements AutoCloseable {
        private final RuntimeCommand.Scope scope;
        private Ticket(RuntimeCommand.Scope scope) { this.scope = scope; }
        @Override public void close() {
            synchronized (PhoneRuntimeBudget.this) { active.remove(scope, this); }
        }
    }
}
