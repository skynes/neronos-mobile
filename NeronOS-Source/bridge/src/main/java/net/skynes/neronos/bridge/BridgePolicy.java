package net.skynes.neronos.bridge;

/** Shared, fail-closed policy for the two processes. No implicit trust in a package name. */
public final class BridgePolicy {
    public static final String CLIENT = "net.skynes.neronos";
    public static final String SYSTEM = CLIENT + ".system";
    public static final String SERVICE = SYSTEM + ".NeronSystemService";
    public static final String ENROLLMENT = SYSTEM + ".OsEnrollmentService";
    public static final String PERMISSION = SYSTEM + ".permission.BIND_NERON";

    public static final int ROM = 1;
    public static final int HAS_WIFI = 2;
    public static final int WIFI_ON = 4;
    public static final int CONFIRM_WIFI = 8;
    public static final int USB_INPUT = 16;
    public static final int WIRED_INPUT = 32;
    public static final int BLUETOOTH_ON = 64;
    public static final int HAS_BLUETOOTH = 128;
    public static final int CONFIRM_BLUETOOTH = 256;
    public static final int DND_ON = 512;
    public static final int HAS_DND = 1024;
    public static final int CONFIRM_DND = 2048;
    public static final int HAS_BRIGHTNESS = 4096;
    public static final int CONFIRM_BRIGHTNESS = 8192;
    public static final int HAS_ROTATION = 16384;
    public static final int CONFIRM_ROTATION = 32768;
    public static final int HAS_TIMEOUT = 65536;
    public static final int CONFIRM_TIMEOUT = 131072;
    public static final int ROTATION_ON = 262144;
    public static final int POWER_SAVE_ON = 524288;
    public static final int HAS_POWER_SAVE = 1048576;
    public static final int CONFIRM_POWER_SAVE = 2097152;

    private static final java.util.regex.Pattern REQUEST_ID =
            java.util.regex.Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private BridgePolicy() {}

    public static boolean validDeviceName(String name) {
        return name != null && !name.isBlank() && name.equals(name.strip())
                && name.codePointCount(0, name.length()) <= 64
                && name.matches("[^\\p{Cc}\\p{Cs}\\u2028-\\u202e\\u2066-\\u2069]+")
                && !Character.isSpaceChar(name.codePointAt(0)) && !Character.isSpaceChar(name.codePointBefore(name.length()));
    }

    public static boolean validRequestId(String requestId) {
        return requestId != null && REQUEST_ID.matcher(requestId).matches();
    }

    public static int displayValue(int operation, int value) {
        return switch (operation) {
            case BridgeV2.OP_BRIGHTNESS -> Math.max(1, Math.min(255, value));
            case BridgeV2.OP_TIMEOUT -> Math.max(15_000, Math.min(86_400_000, value));
            default -> value;
        };
    }

    public static boolean validV2Operation(int operation) {
        return operation == BridgeV2.OP_WIFI || operation == BridgeV2.OP_BLUETOOTH
                || operation == BridgeV2.OP_DND || operation == BridgeV2.OP_BRIGHTNESS
                || operation == BridgeV2.OP_ROTATION || operation == BridgeV2.OP_TIMEOUT
                || operation == BridgeV2.OP_POWER_SAVE;
    }

    public static boolean trustedCaller(int actualUid, int clientUid, String[] packages,
                                        boolean matchingSignature) {
        int appId = actualUid % 100_000;
        return matchingSignature && appId >= 10_000 && appId <= 19_999 && actualUid == clientUid
                && packages != null && packages.length == 1 && CLIENT.equals(packages[0]);
    }

    public static boolean freshConfirmation(long issued, long now) {
        return issued >= 0 && now >= issued && now - issued <= 30_000;
    }

    public static boolean canRequestWifi(int flags) {
        int required = ROM | HAS_WIFI | CONFIRM_WIFI;
        return (flags & required) == required;
    }

    public static boolean canRequestBluetooth(int flags) {
        int required = ROM | HAS_BLUETOOTH | CONFIRM_BLUETOOTH;
        return (flags & required) == required;
    }

    public static boolean canRequestDnd(int flags) {
        int required = ROM | HAS_DND | CONFIRM_DND;
        return (flags & required) == required;
    }

    public static boolean canRequestPowerSave(int flags) {
        int required = ROM | HAS_POWER_SAVE | CONFIRM_POWER_SAVE;
        return (flags & required) == required;
    }

    public static boolean canEnroll(boolean inRom, boolean owner, boolean unlocked, boolean provisioned,
                                    boolean identifierPermission) {
        return inRom && owner && unlocked && provisioned && identifierPermission;
    }

    public static boolean canChangeWifi(boolean inRom, boolean owner, boolean restricted,
                                        boolean unlocked, boolean changePermission) {
        return inRom && owner && !restricted && unlocked && changePermission;
    }
}
