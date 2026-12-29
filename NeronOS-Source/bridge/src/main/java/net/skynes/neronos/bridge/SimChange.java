package net.skynes.neronos.bridge;

public record SimChange(String scope, String requestId, String action, Target target, long expires) {
    public record Target(int id, int card, String iccid, int slot, int port, boolean active, boolean data) {
        public boolean eligible(String action) {
            if (id <= 0 || id == Integer.MAX_VALUE || card < 0 || iccid == null || iccid.isBlank()) return false;
            return switch (action) {
                case "disable" -> active && slot >= 0 && port >= 0;
                case "delete" -> !active && slot == -1 && !data;
                default -> false;
            };
        }
    }

    public boolean accepts(String session, String token, String operation, int id, long now) {
        return now < expires && scope.equals(session) && requestId.equals(token) && action.equals(operation)
                && target.id == id && target.eligible(operation);
    }

    public boolean observed(Target current, boolean identityPresent) {
        if (action.equals("delete")) return current == null && !identityPresent;
        return action.equals("disable") && current != null && target.id == current.id && target.card == current.card
                && target.iccid.equals(current.iccid) && !current.active && current.slot == -1;
    }
}
