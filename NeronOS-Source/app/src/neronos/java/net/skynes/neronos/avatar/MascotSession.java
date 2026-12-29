package net.skynes.neronos.avatar;

/** One native mirror per screen. The host owns the monotonic clock and TTS. */
public final class MascotSession implements AutoCloseable {
    static { System.loadLibrary("neron_mascot"); }

    private static native long create();
    private static native String request(long handle, String input);
    private static native void release(long handle);
    private long handle = create();

    public MascotSession() {
        if (handle == 0) throw new IllegalStateException("Invalid bundled mascot graph");
    }

    public String send(String input) {
        String result = request(handle, input);
        if (result == null) throw new IllegalStateException("Inactive mascot session");
        return result;
    }

    @Override public void close() {
        if (handle != 0) release(handle);
        handle = 0;
    }
}
