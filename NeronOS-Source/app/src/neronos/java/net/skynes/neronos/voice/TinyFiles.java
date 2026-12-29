package net.skynes.neronos.voice;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.zip.GZIPInputStream;

final class TinyFiles {
    static Path path(Context context, TinyModel model) {
        return context.getNoBackupFilesDir().toPath().resolve("tinyasr").resolve(model.file());
    }

    static Path ensure(Context context, TinyModel model, BooleanSupplier active) throws IOException {
        Path target = path(context, model);
        if (Files.isRegularFile(target) && Files.size(target) == model.size()) {
            try (InputStream input = Files.newInputStream(target)) {
                if (verify(input, null, model, active)) return target;
            }
        }
        if (!model.bundled()) throw new IOException("Missing or invalid TinyASR model");
        try (InputStream input = context.getAssets().open("tinyasr/" + model.file())) {
            installRaw(input, target, model, active);
        }
        return target;
    }

    static void install(InputStream source, Path target, TinyModel model, BooleanSupplier active) throws IOException {
        try (InputStream input = new GZIPInputStream(new BufferedInputStream(source), 65536)) {
            installRaw(input, target, model, active);
        }
    }

    static void installRaw(InputStream input, Path target, TinyModel model, BooleanSupplier active) throws IOException {
        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(target.getParent(), "model-", ".part");
        try {
            try (OutputStream output = Files.newOutputStream(temp)) {
                if (!verify(input, output, model, active)) throw new IOException("Invalid TinyASR model");
            }
            if (!active.getAsBoolean()) throw new CancellationException();
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static boolean verify(InputStream input, OutputStream output, TinyModel model, BooleanSupplier active)
            throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        byte[] buffer = new byte[65536];
        int total = 0;
        while (active.getAsBoolean()) {
            int count = input.read(buffer);
            if (count < 0) {
                StringBuilder hex = new StringBuilder();
                for (byte value : digest.digest()) hex.append(Integer.toHexString(256 + (value & 255)), 1, 3);
                return total == model.size() && hex.toString().equals(model.sha256());
            }
            total += count;
            if (total > model.size()) return false;
            digest.update(buffer, 0, count);
            if (output != null) output.write(buffer, 0, count);
        }
        throw new CancellationException();
    }
}
