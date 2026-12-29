package net.skynes.neronos.bridge;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.function.Supplier;

/** Broker-only handoff. No paths, writable aliases or caller-selected IPC destinations. */
public final class PhoneVmInputs {
    private PhoneVmInputs() {}

    public interface Receiver {
        /** Borrowed until return. Only submit/duplicate descriptors here; do not wait for boot. */
        void accept(FileDescriptor guest, FileDescriptor plan) throws IOException;
    }

    // Linux UAPI linux/{memfd,fcntl}.h; not exposed by Android OsConstants.
    private static final int ALLOW_SEALING = 2, ADD_SEALS = 1033, GET_SEALS = 1034;
    private static final int SEALS = 15; // seal, shrink, grow, write

    private static final class Snapshot extends OutputStream {
        final FileDescriptor fd;

        Snapshot() throws ErrnoException {
            fd = Os.memfd_create("neron-vm", OsConstants.MFD_CLOEXEC | ALLOW_SEALING);
        }

        @Override public void write(int value) throws IOException {
            write(new byte[]{(byte) value}, 0, 1);
        }

        @Override public void write(byte[] data, int offset, int count) throws IOException {
            try {
                while (count > 0) {
                    int n = Os.write(fd, data, offset, count);
                    if (n <= 0) throw new IOException("Incomplete snapshot");
                    offset += n;
                    count -= n;
                }
            } catch (ErrnoException e) { throw new IOException(e); }
        }

        void seal() throws IOException {
            try {
                Os.fcntlInt(fd, ADD_SEALS, SEALS);
                if ((Os.fcntlInt(fd, GET_SEALS, 0) & SEALS) != SEALS
                        || Os.lseek(fd, 0, OsConstants.SEEK_SET) != 0) {
                    throw new IOException("Unsealed snapshot");
                }
            } catch (ErrnoException e) { throw new IOException(e); }
        }

        @Override public void close() throws IOException {
            try { Os.close(fd); } catch (ErrnoException e) { throw new IOException(e); }
        }
    }

    public static boolean submit(PhoneVmAdmission request, Supplier<PhoneVmAdmission.LocalState> local,
                                 InputStream guest, InputStream plan, byte[] proof, Receiver receiver) {
        try (Snapshot image = new Snapshot(); Snapshot compose = new Snapshot()) {
            return request.consume(local, guest, plan, proof, image, compose, new PhoneVmAdmission.Handoff() {
                public void seal() throws IOException { image.seal(); compose.seal(); }
                public void deliver() throws IOException { receiver.accept(image.fd, compose.fd); }
            });
        } catch (IOException | ErrnoException | RuntimeException unavailable) {
            request.revoke();
            return false;
        }
    }
}
