package net.skynes.neronos.bridge;

public final class PhoneVmCapabilities {
    public static final int UNKNOWN = 0;
    public static final int FEATURE = 1;
    public static final int PROTECTED = 2;
    public static final int NON_PROTECTED = 4;
    public static final int MANAGE = 8;
    public static final int CUSTOM = 16;

    private PhoneVmCapabilities() {}

    public static int report(boolean feature, int modes, boolean manage, boolean custom) {
        if (!feature) return UNKNOWN;
        int flags = FEATURE;
        if (modes >= 0) flags |= (modes & 3) << 1;
        if (manage) flags |= MANAGE;
        if (custom) flags |= CUSTOM;
        return flags;
    }

    public static boolean hasCustomLinuxPrerequisites(int flags) {
        int required = FEATURE | NON_PROTECTED | MANAGE | CUSTOM;
        return (flags & required) == required && (flags & ~(required | PROTECTED)) == 0;
    }
}
