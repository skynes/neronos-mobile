package net.skynes.neronos.bridge;

public final class SimPolicy {
    public static final String INSTALL = "nos_esim_install_request";
    public static final String ENABLE = "nos_esim_enable_request";
    public static final String DISABLE = "nos_esim_disable_request";
    public static final String RENAME = "nos_esim_rename_request";
    public static final String DELETE = "nos_esim_delete_request";
    public static final String DATA = "nos_sim_data_request";
    public static final String ACTIVITY = BridgePolicy.SYSTEM + ".SimOperationActivity";

    private SimPolicy() {}

    public static boolean validCode(String value) {
        return value != null && value.length() <= 1024
                && value.matches("LPA:1[$][a-zA-Z0-9.-]+[$][^\\s$\\p{Cc}]+([$][^\\s$\\p{Cc}]*){0,2}");
    }

    public static boolean validNickname(String value) {
        return value != null && value.matches("[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N} ._+-]{0,31}")
                && value.equals(value.strip());
    }

    public static boolean edit(String operation) {
        return DISABLE.equals(operation) || RENAME.equals(operation);
    }

    public static boolean sameEditTarget(String expected, String current, int card, int port, int currentPort, boolean active) {
        return card >= 0 && expected != null && !expected.isBlank() && expected.equals(current)
                && (!active || port >= 0 && port == currentPort);
    }

    public static boolean allowed(String operation, int identifier, boolean embedded, boolean active,
                                  boolean canManage, boolean canSelect) {
        if (INSTALL.equals(operation)) return identifier == -1;
        if (identifier <= 0 || identifier == Integer.MAX_VALUE) return false;
        if (edit(operation)) return embedded && canManage && (active || RENAME.equals(operation));
        if (ENABLE.equals(operation) || DELETE.equals(operation)) return embedded && !active && canManage;
        return DATA.equals(operation) && canSelect && (active || embedded && canManage);
    }

    public static boolean deletionTarget(int identifier, String expected, String current, int preferred, int active) {
        return expected != null && !expected.isBlank() && expected.equals(current)
                && preferred != identifier && active != identifier;
    }

    public static boolean selected(int identifier, int preferred, int active) {
        return identifier > 0 && identifier < Integer.MAX_VALUE && preferred == identifier && active == identifier;
    }
}
