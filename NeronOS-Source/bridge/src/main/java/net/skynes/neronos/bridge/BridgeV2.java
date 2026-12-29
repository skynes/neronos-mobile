package net.skynes.neronos.bridge;

/** Shared v2 constants. Keep values stable: they are part of the binder contract. */
public final class BridgeV2 {
    public static final String ACTION_BIND = "net.skynes.neronos.system.BIND_V2";
    public static final int PROTOCOL = 2;

    public static final int OP_WIFI = 1;
    public static final int OP_BLUETOOTH = 2;
    public static final int OP_DND = 3;
    public static final int OP_BRIGHTNESS = 4;
    public static final int OP_ROTATION = 5;
    public static final int OP_TIMEOUT = 6;
    public static final int OP_POWER_SAVE = 7;
    public static final int OP_RENAME = 8;
    public static final int OP_AMBIENT = 9;
    public static final int OP_ROOT_DIAGNOSTIC = 10;
    public static final int OP_POWER_GESTURE = 11;

    public static final int DONE = 1;
    public static final int PENDING_CONFIRMATION = 2;
    public static final int UNSUPPORTED = 3;
    public static final int DENIED = 4;
    public static final int CANCELLED = 5;
    public static final int EXPIRED = 6;
    public static final int REPLAYED = 7;
    public static final int FAILED = 8;

    public static final int DETAIL_NONE = 0;
    public static final int DETAIL_INVALID_REQUEST = 1;
    public static final int DETAIL_NOT_OWNER = 2;
    public static final int DETAIL_NOT_ALLOWED = 3;
    public static final int DETAIL_CONFIRMATION_EXPIRED = 4;
    public static final int DETAIL_REQUESTED = 5;
    public static final int DETAIL_REVOKED = 6;

    private BridgeV2() {}
}
