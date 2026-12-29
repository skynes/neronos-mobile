package net.skynes.neronos.voice;

/** Energy VAD on CaptureMeter's 100 ms frames. A hard cut never yields a command. */
public final class SpeechWindow {
    static final int LIMIT_SECONDS = 14;
    private static final int WAIT_FRAMES = 70;
    private static final int PRE_ROLL = 3;
    private static final int QUIET_FRAMES = 7;
    private static final int MIN_LEVEL = 25; // -45 dBFS

    private int frames;
    private int first;
    private int floor = 100;
    private int consecutive;
    private int quiet;
    private int threshold;
    private boolean complete;
    private final boolean dictation;
    private int previous, beforePrevious, peak;

    public SpeechWindow() { this(false); }

    SpeechWindow(boolean dictation) { this.dictation = dictation; }

    /** True while another frame is needed. */
    public boolean accept(int level) {
        if (complete || frames >= LIMIT_SECONDS * 10 || (first == 0 && frames >= WAIT_FRAMES)) return false;
        frames++;
        if (first == 0) {
            // Estimate the room floor before onset. Keep a short lead-in for initial consonants.
            floor = Math.min(floor, level);
            threshold = Math.max(dictation ? 18 : MIN_LEVEL, floor + (dictation ? 7 : 9));
            consecutive = level >= threshold ? consecutive + 1 : 0;
            if (consecutive >= 2) first = frames - 1;
            else if (dictation && frames >= 3 && level >= threshold && beforePrevious >= threshold) first = frames - 2;
            else if (dictation && frames >= 3 && Math.min(previous, beforePrevious) >= threshold) {
                first = 1;
                quiet = 1;
            }
            if (first != 0) peak = Math.max(previous, Math.max(beforePrevious, level));
            beforePrevious = previous;
            previous = level;
        } else {
            // Hysteresis keeps a quieter syllable or a brief pause in the same utterance.
            peak = Math.max(peak, level);
            int endLevel = dictation ? Math.max(threshold - 3, Math.min(52, peak - 14)) : threshold - 4;
            quiet = level < endLevel ? quiet + 1 : 0;
            if (quiet >= (dictation && peak >= 45 ? 5 : QUIET_FRAMES)) complete = true;
        }
        return !complete && frames < LIMIT_SECONDS * 10 && (first != 0 || frames < WAIT_FRAMES);
    }

    public boolean speaking() { return first != 0; }
    public boolean complete() { return complete; }
    public int start() { return Math.max(0, first - 1 - PRE_ROLL) * CaptureMeter.FRAME; }
    public int end() { return frames * CaptureMeter.FRAME; }
}
