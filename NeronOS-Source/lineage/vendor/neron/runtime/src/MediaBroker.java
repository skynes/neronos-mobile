package net.skynes.neronos.runtime;

import android.os.*;
import android.system.Os;
import android.system.OsConstants;
import java.io.*;
import java.util.function.*;

/** Synchronous control only. No parcelled enrollment, file paths, VM options or callbacks. */
final class MediaBroker extends Binder implements AutoCloseable {
    private static final String API = "net.skynes.neronos.runtime.IMediaOffline.v2";
    private static final int OPEN = FIRST_CALL_TRANSACTION;
    private static final int START = OPEN + 1, STATUS = OPEN + 2, STOP = OPEN + 3;
    private static final int OFFERED = 0, PREPARING = 1, READY = 2, STOPPING = 3, STOPPED = 4, FAILED = 5;
    interface Launch {
        void run(BooleanSupplier live, MediaAdmission request, int uid, byte[] proof,
                 InputStream kernel, InputStream template, Runnable ready) throws Exception;
    }
    private final IntPredicate allowed;
    private final Supplier<MediaAdmission.Binding> enrollment;
    private static final int OFFER = OPEN + 4;
    private final MediaLease leases;
    private final Launch launch;
    private Session current;
    private boolean closed;

    MediaBroker(IntPredicate allowed, Supplier<MediaAdmission.Binding> enrollment, MediaLease leases, Launch launch) {
        super(API);
        this.allowed = allowed;
        this.enrollment = enrollment;
        this.leases = leases;
        this.launch = launch;
    }

    private static void check(Parcel data, Parcel reply, int flags, boolean inputs) {
        if (reply == null || (flags & FLAG_ONEWAY) != 0 || data.dataSize() > 1280
                || data.hasFileDescriptors() != inputs) throw new SecurityException();
        data.enforceInterface(API);
    }

    @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if (code != OPEN && code != OFFER) return super.onTransact(code,data,reply,flags);
        int uid = Binder.getCallingUid();
        check(data,reply,flags,false);
        if (!allowed.test(uid)) throw new SecurityException();
        synchronized (this) {
            if (closed) throw new SecurityException();
            if (current != null) current.expire();
            if (current != null) throw new IllegalStateException("busy");
            if (code == OFFER) {
                data.enforceNoDataAvail();
                byte[] offer = leases.offer(uid);
                reply.writeNoException();
                reply.writeByteArray(offer);
                return true;
            }
            IBinder life = data.readStrongBinder();
            byte[] body = data.createByteArray();
            byte[] signature = new byte[64];
            data.readByteArray(signature);
            data.enforceNoDataAvail();
            if (life == null || life instanceof Binder) throw new SecurityException();
            leases.accept(uid,body,signature);
            Session next;
            try {
                next = new Session(uid,life);
                life.linkToDeath(next,0);
                current = next;
            } catch (RemoteException | RuntimeException e) { leases.revoke(); throw e; }
            reply.writeNoException();
            reply.writeStrongBinder(next);
            reply.writeByteArray(next.request.message());
        }
        return true;
    }

    @Override public synchronized void close() {
        closed = true;
        leases.revoke();
        if (current != null) current.cancel();
    }

    private static void validate(ParcelFileDescriptor file, long length) throws Exception {
        var fd = file.getFileDescriptor();
        var stat = Os.fstat(fd);
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size != length
                || (Os.fcntlInt(fd,OsConstants.F_GETFL,0) & OsConstants.O_ACCMODE) != OsConstants.O_RDONLY
                || Os.lseek(fd,0,OsConstants.SEEK_CUR) != 0) throw new SecurityException();
    }

    // All transitions under the enclosing broker lock. Never release an active slot on a stop request.
    private final class Session extends Binder implements IBinder.DeathRecipient {
        private final int uid;
        private final IBinder life;
        private final MediaAdmission request;
        private volatile int state = OFFERED;

        Session(int uid, IBinder life) {
            super(API);
            this.uid = uid;
            this.life = life;
            request = new MediaAdmission(enrollment,SystemClock::elapsedRealtime,uid);
        }
        void expire() {
            if (state == OFFERED && !request.pending()) cancel();
            else if ((state == PREPARING || state == READY) && (!life.isBinderAlive() || !request.authorized())) cancel();
        }
        void cancel() {
            request.revoke();
            if (state == OFFERED) finish(STOPPED);
            else if (state == PREPARING || state == READY) state = STOPPING;
        }
        void finish(int result) {
            request.revoke();
            state = result;
            if (current == this) { leases.revoke(); current = null; }
            try { life.unlinkToDeath(this,0); } catch (java.util.NoSuchElementException dead) { /* already gone */ }
        }
        @Override public void binderDied() {
            synchronized (MediaBroker.this) { cancel(); }
        }
        boolean live() { return (state == PREPARING || state == READY) && life.isBinderAlive(); }
        void ready() {
            synchronized (MediaBroker.this) {
                expire();
                if (state == PREPARING) state = READY;
            }
        }
        void run(byte[] proof, ParcelFileDescriptor kernel, ParcelFileDescriptor template) {
            boolean ok = false;
            try (var k = new ParcelFileDescriptor.AutoCloseInputStream(kernel);
                 var t = new ParcelFileDescriptor.AutoCloseInputStream(template)) {
                validate(kernel,RuntimeInputs.KERNEL);
                validate(template,RuntimeInputs.TEMPLATE_SIZE);
                if (!live()) return;
                launch.run(this::live,request,uid,proof,k,t,this::ready);
                ok = true;
            } catch (SecurityException denied) {
                ok = state == STOPPING; // cancellation during staging, after cleanup
            } catch (Exception | LinkageError denied) { /* don't disclose platform exceptions */ }
            finally {
                synchronized (MediaBroker.this) { finish(ok ? STOPPED : FAILED); }
            }
        }
        void start(Parcel data) {
            byte[] proof = new byte[64];
            data.readByteArray(proof);
            ParcelFileDescriptor kernel = null, template = null;
            boolean handedOff = false;
            try {
                kernel = data.readFileDescriptor();
                template = data.readFileDescriptor();
                data.enforceNoDataAvail();
                if (kernel == null || template == null) throw new SecurityException();
                final var k = kernel;
                final var t = template;
                synchronized (MediaBroker.this) {
                    expire();
                    if (current != this || state != OFFERED || !life.isBinderAlive()) throw new SecurityException();
                    state = PREPARING;
                    try { new Thread(() -> run(proof,k,t),"media-boot").start(); }
                    catch (RuntimeException | Error e) { finish(FAILED); throw e; }
                    handedOff = true;
                }
            } finally {
                if (!handedOff) {
                    if (kernel != null) try { kernel.close(); } catch (IOException ignored) {}
                    if (template != null) try { template.close(); } catch (IOException ignored) {}
                }
            }
        }
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code < START || code > STOP) return super.onTransact(code,data,reply,flags);
            int caller = Binder.getCallingUid();
            if (caller != uid || (code != STOP && !allowed.test(caller))) throw new SecurityException();
            check(data,reply,flags,code == START);
            if (code == START) start(data);
            else data.enforceNoDataAvail();
            synchronized (MediaBroker.this) {
                if (code == STOP) cancel(); else expire();
                reply.writeNoException();
                reply.writeInt(state);
            }
            return true;
        }
    }
}
