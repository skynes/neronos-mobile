package net.skynes.neronos.bridge;

import java.util.List;

public final class SimProvision {
    public record Profile(int id, int card, String iccid, boolean active, String name) {
        public boolean usable() {
            return id > 0 && id < Integer.MAX_VALUE && card >= 0 && iccid != null && !iccid.isBlank();
        }

        public boolean matches(Profile other) {
            return other != null && id == other.id && card == other.card && iccid.equals(other.iccid);
        }
    }

    public interface Device {
        boolean authorized();
        List<Profile> profiles();
        boolean selected(int id);
        boolean roaming(int id);
        void apply(String step, Profile target) throws Exception;
        void pause() throws InterruptedException;
    }

    public static final class Stop extends Exception {
        public final String status;
        public Stop(String status) { this.status = status; }
    }

    public static boolean validRequest(String scope, String requestId) {
        return scope != null && scope.matches("[a-f0-9]{64}") && requestId != null
                && requestId.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}");
    }

    private final Device device;
    public volatile String step = "preflight";
    public volatile int subscriptionId = -1;

    public SimProvision(Device device) { this.device = device; }

    private void check() throws Stop {
        if (!device.authorized()) throw new Stop("blocked");
    }

    private Profile added(List<Profile> before) throws Stop {
        Profile found = null;
        for (var item : device.profiles()) {
            if (!item.usable()) throw new Stop("ambiguous_profile");
            if (before.stream().anyMatch(old -> old.matches(item))) continue;
            if (found != null || item.active || before.stream().anyMatch(old -> old.id == item.id || old.iccid.equals(item.iccid))) {
                throw new Stop("ambiguous_profile");
            }
            found = item;
        }
        return found;
    }

    private Profile current(Profile target) throws Stop {
        for (var item : device.profiles()) if (target.matches(item)) return item;
        throw new Stop("profile_changed");
    }

    public String run(String nickname, boolean roaming) {
        try {
            check();
            var before = device.profiles();
            if (before.stream().anyMatch(item -> !item.usable())) return "ambiguous_profile";
            step = "download";
            check();
            device.apply(step, null);
            Profile target = null;
            for (int attempt = 0; attempt < 30 && target == null; attempt++) {
                check();
                target = added(before);
                if (target == null) device.pause();
            }
            if (target == null) return "unverified";
            subscriptionId = target.id;
            for (String action : List.of("rename", "enable", "data", "roaming")) {
                step = action;
                check();
                boolean active = action.equals("data") || action.equals("roaming");
                var profile = current(target);
                if (profile.active != active || !action.equals("rename") && !nickname.equals(profile.name)
                        || action.equals("roaming") && !device.selected(target.id)) return "profile_changed";
                device.apply(action, target);
                boolean observed = false;
                for (int attempt = 0; attempt < 30; attempt++) {
                    check();
                    var latest = current(target);
                    observed = nickname.equals(latest.name) && switch (action) {
                        case "rename" -> !latest.active;
                        case "enable" -> latest.active;
                        case "data" -> latest.active && device.selected(target.id);
                        default -> latest.active && device.selected(target.id) && device.roaming(target.id) == roaming;
                    };
                    if (observed) break;
                    device.pause();
                }
                if (!observed) return "unverified";
            }
            return "configured";
        } catch (Stop stopped) { return stopped.status; }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return "unknown"; }
        catch (Exception failed) { return "unknown"; }
    }
}
