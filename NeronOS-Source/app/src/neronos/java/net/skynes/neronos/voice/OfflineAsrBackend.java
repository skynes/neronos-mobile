package net.skynes.neronos.voice;

import android.content.Context;

import net.skynes.neronos.LocalCommand;

import org.json.JSONException;

import java.io.IOException;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * Pluggable offline ASR boundary. Implementations must never use the network
 * and must preserve the verification contract before returning a command.
 */
public interface OfflineAsrBackend extends AutoCloseable {
    void prepare(Context app, BooleanSupplier active) throws IOException;

    LocalCommand.Speech recognize(short[] pcm, BooleanSupplier active)
            throws IOException, JSONException, CancellationException;

    String utterance(short[] pcm, SpeechWindow window, BooleanSupplier active, VoiceWorker.Mode mode)
            throws IOException, JSONException, CancellationException;

    @Override void close();
}
