package net.skynes.neronos.bridge;

public final class RootPolicy {
    public static final java.util.List<String> PROGRAMS = java.util.List.of(
            "root_uid", "root_selinux", "root_saver_on", "root_saver_off", "root_reboot");
    public enum Decision { DENY, ASK, AUTO }
    public enum Risk { DIAGNOSTIC, REVERSIBLE, CRITICAL }

    private RootPolicy() {}

    public static int opcode(String program) {
        if ("root_uid".equals(program)) return 1;
        if ("root_selinux".equals(program)) return 2;
        if ("root_saver_on".equals(program)) return 3;
        if ("root_saver_off".equals(program)) return 4;
        if ("root_reboot".equals(program)) return 5;
        return 0;
    }

    public static Risk risk(String program) {
        return switch (opcode(program)) {
            case 1, 2 -> Risk.DIAGNOSTIC;
            case 3, 4 -> Risk.REVERSIBLE;
            case 5 -> Risk.CRITICAL;
            default -> null;
        };
    }

    public static String output(String program) {
        return switch (opcode(program)) {
            case 1 -> "0";
            case 2 -> "Enforcing";
            case 3 -> "on";
            case 4 -> "off";
            default -> throw new IllegalArgumentException("No synchronous result");
        };
    }

    public static Decision decideProgram(String level, String program, boolean delegated) {
        if (delegated && "Full".equals(level) && "root_reboot".equals(program)) return Decision.AUTO;
        return decide(level, risk(program), delegated);
    }

    public static Decision decide(String level, Risk risk, boolean delegated) {
        if (!delegated || level == null || risk == null) return Decision.DENY;
        return switch (level) {
            case "Standard" -> risk == Risk.CRITICAL ? Decision.DENY : Decision.ASK;
            case "Extended" -> risk == Risk.DIAGNOSTIC ? Decision.AUTO : Decision.ASK;
            case "Full" -> risk == Risk.CRITICAL ? Decision.ASK : Decision.AUTO;
            default -> Decision.DENY;
        };
    }
}
