package net.skynes.neronos.voice;

/** PCM16 mono. Report level on a -60…0 dBFS scale and require a sustained signal. */
public final class CaptureMeter {
    public static final int RATE = 16_000;
    public static final int TEST_SECONDS = 10;
    public static final int COMMAND_SECONDS = 4;
    static final int FRAME = RATE / 10;

    private int audibleFrames;

    int measure(short[] samples, int offset) {
        return measure(samples, offset, false);
    }

    int measure(short[] samples, int offset, boolean dictation) {
        long energy = 0;
        for (int i = offset; i < offset + FRAME; i++) {
            int sample = samples[i];
            energy += (long) sample * sample;
        }
        double meanSquare = energy / (double) FRAME;
        if (meanSquare >= 64 * 64) audibleFrames++;
        if (energy == 0) return 0;
        double db = 10 * Math.log10(meanSquare / (32768.0 * 32768.0));
        return Math.max(0, Math.min(100, (int) Math.round(100 * (1 + (db + (dictation ? 12 : 0)) / 60))));
    }

    static int amplify(short[] samples, int start, int end) {
        int peak = 0;
        for (int index = start; index < end; index++) peak = Math.max(peak, Math.abs((int) samples[index]));
        int gain = peak == 0 ? 1 : Math.max(1, Math.min(32, 16384 / peak));
        if (gain > 1) {
            for (int index = start; index < end; index++) samples[index] = (short) (samples[index] * gain);
        }
        return gain;
    }

    boolean hasSignal() { return audibleFrames >= 2; }

    static boolean sameInput(int requested, int actual, boolean usbSource) {
        return requested > 0 && requested == actual && usbSource;
    }
}
