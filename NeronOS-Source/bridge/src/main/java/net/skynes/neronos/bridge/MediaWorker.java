package net.skynes.neronos.bridge;

import android.content.*;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.function.*;

/** Personal Worker control plane. Call on a worker thread; unbind after close or binder failure. */
public final class MediaWorker implements AutoCloseable {
    private static final String RUNTIME = "net.skynes.neronos.runtime";
    private static final String API = RUNTIME + ".IMediaOffline.v2";
    private static final int OPEN = IBinder.FIRST_CALL_TRANSACTION;
    private static final int START = OPEN + 1, STATUS = OPEN + 2, STOP = OPEN + 3;
    public enum State { OFFERED, PREPARING, READY, STOPPING, STOPPED, FAILED }
    private final IBinder handle;
    private final byte[] challenge;
    private final long opened;
    private boolean submitted;

    /** The Worker must independently know its scope and pins, not sign arbitrary broker bytes. */
    public record Grant(String owner, String agent, String device, String binding, String lease,
                        long generation, String guest, String plan, long expires, long keyEpoch) {
        public Grant {
            for (var id : new String[]{owner,agent,device,binding,lease})
                if (id == null || !id.matches("[a-zA-Z0-9:_-]{1,128}")) throw new IllegalArgumentException();
            if (generation < 1 || expires <= 0 || keyEpoch < 0 || !guest.matches("[a-f0-9]{64}")
                    || !plan.matches("[a-f0-9]{64}")) throw new IllegalArgumentException();
        }
        boolean matches(byte[] bytes) {
            String prefix = String.join("\n","neron.media.start.v1","phone-vm","offline",owner,agent,device,binding,
                    lease,Long.toString(generation),guest,plan,Integer.toString(android.os.Process.myUid()),
                    Long.toString(expires),Long.toString(keyEpoch),"3072","180","30000","");
            String value = new String(bytes,StandardCharsets.US_ASCII);
            return value.startsWith(prefix) && value.substring(prefix.length()).matches("[0-9a-f]{64}");
        }
    }

    private static ComponentName target(Context context) throws PackageManager.NameNotFoundException {
        var component = new ComponentName(RUNTIME,RUNTIME + ".MediaService");
        var pm = context.getPackageManager();
        var service = pm.getServiceInfo(component,0);
        if (!service.exported || !"net.skynes.neronos.system.permission.BIND_NERON".equals(service.permission)
                || (service.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) == 0
                || pm.getPackageInfo(RUNTIME,0).sharedUserId != null
                || pm.checkSignatures(RUNTIME,"android") != PackageManager.SIGNATURE_MATCH) throw new SecurityException();
        return component;
    }

    public static boolean installed(Context context) {
        try { target(context); return true; }
        catch (PackageManager.NameNotFoundException | SecurityException absent) { return false; }
    }

    public static boolean bind(Context context, ServiceConnection connection) throws PackageManager.NameNotFoundException {
        return context.bindService(new Intent().setComponent(target(context)),connection,Context.BIND_AUTO_CREATE);
    }

    /** One holder per personal OS Worker. Invalidation wins even while signing or opening Binder. */
    public static final class Lifetime implements AutoCloseable {
        private final String device, binding;
        private boolean closed;
        private Request current;
        public Lifetime(String device, String binding) { this.device = device; this.binding = binding; }
        public Request begin() { return begin(null); }
        public synchronized Request begin(String id) {
            if (closed || current != null) throw new SecurityException();
            return current = new Request(id);
        }
        public synchronized void stop(String id) {
            if (current != null && id != null && id.equals(current.id)) current.stopping = true;
        }
        public final class Request implements AutoCloseable {
            private final String id;
            private volatile boolean stopping;
            private MediaWorker worker;
            private boolean opening;
            private Request(String id) { this.id = id; }
            public boolean stopping() { return stopping; }
            public boolean current() {
                synchronized (Lifetime.this) { return current == this && !closed; }
            }
            public boolean active(Review review) {
                synchronized (Lifetime.this) {
                    return current == this && !closed && !stopping && device.equals(review.grant.device())
                            && binding.equals(review.grant.binding()) && SystemClock.elapsedRealtime() < review.grant.expires();
                }
            }
            public MediaWorker connect(IBinder broker, Review review, byte[] signature) throws RemoteException {
                synchronized (Lifetime.this) {
                    if (opening || !active(review)) throw new SecurityException();
                    opening = true;
                }
                MediaWorker remote = new MediaWorker(broker,review,signature);
                synchronized (Lifetime.this) {
                    if (active(review)) return worker = remote;
                }
                remote.close();
                throw new SecurityException();
            }
            @Override public void close() {
                synchronized (Lifetime.this) { if (current == this) revoke(); }
            }
        }
        public synchronized void revoke() {
            MediaWorker remote = current == null ? null : current.worker;
            current = null;
            // May be invoked by the main thread or while the registration queue is blocked on a poll.
            if (remote != null) java.util.concurrent.ForkJoinPool.commonPool().execute(() -> {
                try { remote.close(); } catch (RemoteException | RuntimeException disconnected) { /* binder gone */ }
            });
        }
        @Override public synchronized void close() { closed = true; revoke(); }
    }

    public static String offer(IBinder broker) throws RemoteException {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(API);
            if (!broker.transact(OPEN+4,data,reply,0)) throw new SecurityException();
            reply.readException();
            byte[] bytes = reply.createByteArray();
            reply.enforceNoDataAvail();
            if (bytes == null || bytes.length > 512) throw new SecurityException();
            return new String(bytes,StandardCharsets.US_ASCII);
        } finally { reply.recycle(); data.recycle(); }
    }

    /** Only the locally reconstructed device challenge may go to IOsEnrollment.worker(). */
    public static final class Review {
        private final String body;
        public final String challenge;
        public final Grant grant;
        public Review(String offer, String body, String device, String binding, String workerKey)
                throws GeneralSecurityException {
            if (body.length() > 900 || !body.startsWith(offer + "\n")) throw new SecurityException();
            var f = body.split("\n",-1);
            String uuid = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
            if (f.length != 19 || !f[0].equals("neron.media.lease.v1") || !f[1].equals("phone-vm")
                    || !f[2].equals("offline") || !f[3].equals("3072") || !f[4].equals("180")
                    || !f[5].equals("efb69792988c2b2345a15fcef2130fd7e446f3539a4aa4e29496cf54d2268777")
                    || !f[6].equals("f96f0a807598654c7c5f60372de35074c29a934e442abfafd68ac5246c532aa7")
                    || !f[7].equals(Integer.toString(android.os.Process.myUid())) || offer.split("\n",-1).length != 13
                    || !f[15].equals(device) || !device.matches("os-v1:"+uuid) || !f[16].equals(binding)
                    || !binding.matches(uuid) || !f[17].matches(uuid) || !f[18].equals(workerKey)) throw new SecurityException();
            for (int i : new int[]{11,12,13,14,18}) if (!f[i].matches("[a-f0-9]{64}")) throw new SecurityException();
            grant = new Grant(f[13],f[14],device,binding,f[17],Long.parseLong(f[9]),f[5],f[6],
                    Long.parseLong(f[10]),Long.parseLong(f[8]));
            long left = grant.expires() - SystemClock.elapsedRealtime();
            if (left <= 210000 || left > 240000) throw new SecurityException();
            this.body = body;
            challenge = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest(("neron.media.proof.v1\n"+body).getBytes(StandardCharsets.US_ASCII)));
        }
    }

    MediaWorker(IBinder broker, Review review, byte[] signature) throws RemoteException {
        this(broker,new Binder(),review,signature);
    }
    MediaWorker(IBinder broker, IBinder lifetime, Review review, byte[] signature) throws RemoteException {
        if (signature == null || signature.length != 64) throw new SecurityException();
        opened = SystemClock.elapsedRealtime();
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(API);
            data.writeStrongBinder(lifetime);
            data.writeByteArray(review.body.getBytes(StandardCharsets.US_ASCII));
            data.writeByteArray(signature);
            if (!broker.transact(OPEN,data,reply,0)) throw new SecurityException();
            reply.readException();
            handle = reply.readStrongBinder();
            challenge = reply.createByteArray();
            reply.enforceNoDataAvail();
            if (handle == null || challenge == null || challenge.length > 1200) throw new SecurityException();
        } finally { reply.recycle(); data.recycle(); }
    }

    public synchronized State start(Supplier<Grant> current, PrivateKey workerKey,
                                    ParcelFileDescriptor kernel, ParcelFileDescriptor template)
            throws RemoteException, GeneralSecurityException {
        if (submitted) throw new IllegalStateException();
        submitted = true;
        Grant grant = current.get();
        if (grant == null || !grant.matches(challenge) || !fresh(grant)) throw new SecurityException();
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(workerKey);
        signer.update(challenge);
        byte[] proof = signer.sign();
        if (!grant.equals(current.get()) || !fresh(grant)) throw new SecurityException();
        return call(START,proof,kernel,template);
    }
    private boolean fresh(Grant grant) {
        long now = SystemClock.elapsedRealtime();
        return now >= opened && now - opened < 30000 && now < grant.expires();
    }
    private State call(int code, byte[] proof, ParcelFileDescriptor kernel, ParcelFileDescriptor template)
            throws RemoteException {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(API);
            if (code == START) {
                data.writeByteArray(proof);
                data.writeFileDescriptor(kernel.getFileDescriptor());
                data.writeFileDescriptor(template.getFileDescriptor());
            }
            if (!handle.transact(code,data,reply,0)) throw new SecurityException();
            reply.readException();
            int state = reply.readInt();
            reply.enforceNoDataAvail();
            if (state < 0 || state >= State.values().length) throw new SecurityException();
            return State.values()[state];
        } finally { reply.recycle(); data.recycle(); }
    }
    public State status() throws RemoteException { return call(STATUS,null,null,null); }
    @Override public void close() throws RemoteException { call(STOP,null,null,null); }
}
