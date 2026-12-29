package com.f2p.neron.classes.device;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Objects;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class SealedUpdateStream extends InputStream {
    static final int BLOCK = 1 << 20;
    private static final int TAG = 16;

    record Artifact(String kind, String hash, long size, long offset) {
        Artifact {
            if (!("apk".equals(kind) || "ota".equals(kind)) || hash == null || !hash.matches("[a-f0-9]{64}")
                    || size <= 0 || size > 3072L * BLOCK || size + ((size + BLOCK - 1) / BLOCK) * TAG > 3072L * BLOCK
                    || ("apk".equals(kind) && size > 512L * BLOCK) || offset < 0 || offset >= size) {
                throw new IllegalArgumentException("Invalid sealed update");
            }
        }

        long start() { return offset / BLOCK * (BLOCK + TAG); }
        long length() { return size + ((size + BLOCK - 1) / BLOCK) * TAG; }
        String resource() { return kind + "/" + hash + ("ota".equals(kind) ? ".zip" : ".apk"); }
    }

    private final InputStream source;
    private final Artifact artifact;
    private final byte[] key;
    private final byte[] encrypted = new byte[BLOCK + TAG];
    private final byte[] plain = new byte[BLOCK];
    private long index;
    private int position, limit;
    private boolean closed;

    SealedUpdateStream(InputStream source, Artifact artifact, byte[] key) {
        if (key.length != 32) throw new IllegalArgumentException();
        this.source = source;
        this.artifact = artifact;
        this.key = key.clone();
        index = artifact.offset / BLOCK;
    }

    private boolean fill() throws IOException {
        long remaining = artifact.size - index * BLOCK;
        if (remaining <= 0) return false;
        int count = (int) Math.min(BLOCK, remaining);
        try {
            if (source.readNBytes(encrypted, 0, count + TAG) != count + TAG) throw new EOFException();
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            byte[] nonce = ByteBuffer.allocate(12).putInt(0).putLong(index).array();
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            String aad = "neron-sealed-v1:" + artifact.kind + ":" + artifact.hash + ":" + artifact.size + ":" + index;
            cipher.updateAAD(aad.getBytes(StandardCharsets.US_ASCII));
            if (cipher.doFinal(encrypted, 0, count + TAG, plain) != count
                    || (remaining == count && source.read() != -1)) throw new IOException("Invalid sealed length");
            position = (int) Math.max(0, artifact.offset - index * BLOCK);
            limit = count;
            index++;
            return true;
        } catch (GeneralSecurityException invalid) {
            throw new IOException("Sealed update authentication failed");
        }
    }

    @Override public int read(byte[] output, int start, int count) throws IOException {
        Objects.checkFromIndexSize(start, count, output.length);
        if (closed) throw new IOException("Closed update");
        if (count == 0) return 0;
        try {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Cancelled update");
            if (position == limit && !fill()) return -1;
            int copied = Math.min(count, limit - position);
            System.arraycopy(plain, position, output, start, copied);
            position += copied;
            return copied;
        } catch (IOException | RuntimeException failure) {
            close();
            throw failure;
        }
    }

    @Override public int read() throws IOException {
        byte[] single = new byte[1];
        return read(single, 0, 1) < 0 ? -1 : single[0] & 255;
    }

    @Override public void close() throws IOException {
        if (closed) return;
        closed = true;
        Arrays.fill(key, (byte) 0);
        Arrays.fill(plain, (byte) 0);
        source.close();
    }
}
