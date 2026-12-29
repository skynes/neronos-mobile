package net.skynes.neronos.networkpolicy;

record Threshold(long limit, long warning) {
    static boolean valid(String action, long value) {
        return ("limit".equals(action) || "warning".equals(action))
                && (value == -1 || value > 0 && value <= 9007199254740991L);
    }

    static Threshold change(String action, long value, long limit, long warning) {
        if (!valid(action, value)) throw new IllegalArgumentException();
        if ("limit".equals(action)) limit = value;
        else warning = value;
        return limit >= 0 && warning >= limit ? null : new Threshold(limit, warning);
    }
}
