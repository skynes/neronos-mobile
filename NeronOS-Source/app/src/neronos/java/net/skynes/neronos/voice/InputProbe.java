package net.skynes.neronos.voice;

import android.Manifest;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.SystemClock;

import androidx.annotation.RequiresPermission;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import static net.skynes.neronos.voice.CaptureMeter.FRAME;
import static net.skynes.neronos.voice.CaptureMeter.RATE;

/** Blocking operations for a serial audio worker. No files, audio focus changes or global routes. */
public final class InputProbe {
    // One serial worker owns this probe. Cancellation can also arrive from the UI thread.
    private AudioRecord input;
    private AudioTrack output;

    InputProbe() {}

    public static final class WrongRoute extends Exception {}
    static final class Silenced extends IllegalStateException {}
    public interface Progress {
        void frame(int tenths, int level);
    }
    /** Read only the completed prefix on the audio worker. Return false to end capture early. */
    public interface FrameReader {
        boolean accept(short[] pcm, int end, int level);
    }
    public record Clip(short[] pcm, boolean hasSignal) implements AutoCloseable {
        @Override public void close() { Arrays.fill(pcm, (short) 0); }
    }

    public static boolean isUsb(AudioDeviceInfo device) {
        if (device == null || !device.isSource()) return false;
        int type = device.getType();
        return type == AudioDeviceInfo.TYPE_USB_DEVICE || type == AudioDeviceInfo.TYPE_USB_HEADSET
                || type == AudioDeviceInfo.TYPE_USB_ACCESSORY;
    }

    public static AudioDeviceInfo firstUsb(AudioManager audio) {
        for (AudioDeviceInfo input : audio.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (isUsb(input)) return input;
        }
        return null;
    }

    /** The built-in phone microphone. Null means the normal Android system route. */
    public static AudioDeviceInfo firstSystem(AudioManager audio) {
        for (AudioDeviceInfo input : audio.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (!input.isSource()) continue;
            int type = input.getType();
            if (type == AudioDeviceInfo.TYPE_BUILTIN_MIC) return input;
        }
        return null;
    }

    /** Null is the system microphone and is always a valid selection. */
    public static boolean present(AudioManager audio, AudioDeviceInfo selected) {
        if (selected == null) return true;
        for (AudioDeviceInfo input : audio.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (input.isSource() && input.getId() == selected.getId()) return true;
        }
        return false;
    }

    private static void verify(AudioRecord recorder, AudioDeviceInfo requested) throws WrongRoute {
        AudioDeviceInfo actual = recorder.getRoutedDevice();
        if (requested == null) {
            // Null deliberately means the system microphone. Never silently route to USB.
            if (actual != null && isUsb(actual)) throw new WrongRoute();
            return;
        }
        if (actual == null || actual.getId() != requested.getId()
                || isUsb(actual) != isUsb(requested)) throw new WrongRoute();
    }

    private static void check(BooleanSupplier active) {
        if (!active.getAsBoolean()) throw new CancellationException();
    }

    private static AudioFormat format(int channels) {
        return new AudioFormat.Builder().setSampleRate(RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(channels).build();
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    Clip record(AudioDeviceInfo requested, boolean diagnostic, BooleanSupplier active,
                Progress progress) throws WrongRoute {
        int seconds = diagnostic ? CaptureMeter.TEST_SECONDS : CaptureMeter.COMMAND_SECONDS;
        return captureUntil(requested, seconds, active, (pcm, end, level) -> {
            progress.frame(end / FRAME, level);
            return true;
        });
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    public static Clip recordUntil(AudioDeviceInfo requested, int seconds, BooleanSupplier active,
                                   FrameReader reader) throws WrongRoute {
        return new InputProbe().captureUntil(requested, seconds, active, reader);
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    Clip captureUntil(AudioDeviceInfo requested, int seconds, BooleanSupplier active,
                      FrameReader reader) throws WrongRoute {
        return captureUntil(requested, seconds, active, false, reader);
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    Clip captureUntil(AudioDeviceInfo requested, int seconds, BooleanSupplier active,
                      boolean dictation, FrameReader reader) throws WrongRoute {
        if (seconds < 1 || seconds > CaptureMeter.TEST_SECONDS + CaptureMeter.COMMAND_SECONDS) {
            throw new IllegalArgumentException("Invalid capture duration");
        }
        check(active);
        if (requested != null && !requested.isSource()) throw new WrongRoute();
        int size = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (size <= 0) throw new IllegalStateException();
        short[] pcm = new short[seconds * RATE];
        CaptureMeter meter = new CaptureMeter();
        AudioRecord recorder = new AudioRecord.Builder()
                .setAudioSource(dictation ? MediaRecorder.AudioSource.MIC : MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(format(AudioFormat.CHANNEL_IN_MONO))
                .setBufferSizeInBytes(Math.max(size, FRAME * 4)).build();
        boolean keep = false;
        try {
            synchronized (this) {
                input = recorder;
                check(active);
                if (requested != null && !recorder.setPreferredDevice(requested)) throw new WrongRoute();
                recorder.startRecording();
                if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                    throw new IllegalStateException();
                }
            }
            long start = SystemClock.elapsedRealtime();
            // Some HALs publish the first route asynchronously. Do not consume data on an unknown route.
            while (SystemClock.elapsedRealtime() - start < 500) {
                synchronized (this) {
                    check(active);
                    if (requested == null || recorder.getRoutedDevice() != null) break;
                }
                SystemClock.sleep(10);
            }
            int offset = 0;
            while (offset < pcm.length) {
                check(active);
                if (SystemClock.elapsedRealtime() - start > seconds * 1000L + 2500) {
                    throw new IllegalStateException();
                }
                int n;
                synchronized (this) {
                    check(active);
                    verify(recorder, requested);
                    n = recorder.read(pcm, offset, FRAME - offset % FRAME, AudioRecord.READ_NON_BLOCKING);
                    if (n > 0) verify(recorder, requested);
                    if (n > 0 && (offset + n) % FRAME == 0) {
                        var configuration = recorder.getActiveRecordingConfiguration();
                        if (configuration != null && configuration.isClientSilenced()) throw new Silenced();
                    }
                }
                if (n < 0) throw new IllegalStateException();
                if (n == 0) {
                    SystemClock.sleep(15);
                    continue;
                }
                offset += n;
                if (offset % FRAME == 0) {
                    if (!reader.accept(pcm, offset, meter.measure(pcm, offset - FRAME, dictation))) break;
                }
            }
            check(active);
            keep = true;
            return new Clip(pcm, meter.hasSignal());
        } finally {
            if (!keep) Arrays.fill(pcm, (short) 0);
            stop();
        }
    }

    void play(Clip clip, BooleanSupplier active) {
        check(active);
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(format(AudioFormat.CHANNEL_OUT_MONO))
                .setBufferSizeInBytes(clip.pcm.length * 2)
                .setTransferMode(AudioTrack.MODE_STATIC).build();
        try {
            synchronized (this) {
                output = track;
                check(active);
                if (track.write(clip.pcm, 0, clip.pcm.length) != clip.pcm.length) throw new IllegalStateException();
                check(active);
                track.play();
            }
            long deadline = SystemClock.elapsedRealtime() + clip.pcm.length * 1000L / RATE + 2000;
            while (true) {
                synchronized (this) {
                    check(active);
                    if (track.getPlaybackHeadPosition() >= clip.pcm.length) break;
                }
                if (SystemClock.elapsedRealtime() > deadline) throw new IllegalStateException();
                SystemClock.sleep(25);
            }
        } finally {
            stop();
        }
    }

    /** Invalidate the turn before calling this. Never wait for VAD, decoding or a full buffer. */
    synchronized void stop() {
        if (input != null) {
            AudioRecord recorder = input;
            input = null;
            try {
                if (recorder.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) recorder.stop();
            } catch (IllegalStateException disconnected) {
                // The audio server may have lost the USB route already.
            } finally {
                recorder.release();
            }
        }
        if (output != null) {
            output.release();
            output = null;
        }
    }
}
