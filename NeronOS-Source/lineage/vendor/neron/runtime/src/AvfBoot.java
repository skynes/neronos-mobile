package net.skynes.neronos.runtime;

import android.app.KeyguardManager;
import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.PowerManager;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.os.UserManager;
import java.io.*;
import java.nio.file.Path;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** Two private offline profiles, no networking, disks, shared paths, agent API or user payload. */
final class AvfBoot {
    private static final String PREFIX = "android.system.virtualmachine.VirtualMachine";
    private static final String NAME = "neron_boot_check";
    private static final String READY = "NERON_LINUX_ARM64_PID1_READY";
    private static final String[] PARAMS = {"rdinit=/init", "neron.poweroff=1", "console=ttyS0",
        "earlycon=uart8250,mmio,0x3f8", "keep_bootcon", "panic=1", "initcall_blacklist=hyperv_init"};

    static boolean permitted(Context c) {
        var users = c.getSystemService(UserManager.class);
        return users.isSystemUser() && users.isUserUnlocked() && !c.getSystemService(KeyguardManager.class).isDeviceLocked()
            && c.checkSelfPermission("android.permission.MANAGE_VIRTUAL_MACHINE") == PackageManager.PERMISSION_GRANTED
            && c.checkSelfPermission("android.permission.USE_CUSTOM_VIRTUAL_MACHINE") == PackageManager.PERMISSION_GRANTED;
    }

    private static boolean supported(Context c) {
        try {
            if (!permitted(c)) return false;
            Class<?> type = Class.forName(PREFIX + "Manager");
            Object manager = c.getSystemService(type);
            return manager != null && (((int) type.getMethod("getCapabilities").invoke(manager)) & type.getField("CAPABILITY_NON_PROTECTED_VM").getInt(null)) != 0;
        } catch (Exception | LinkageError unavailable) { return false; }
    }

    static MediaAdmission.Resources resources(Context c) {
        var memory = new ActivityManager.MemoryInfo();
        c.getSystemService(ActivityManager.class).getMemoryInfo(memory);
        var power = c.getSystemService(PowerManager.class);
        var battery = c.getSystemService(android.os.BatteryManager.class);
        return new MediaAdmission.Resources(memory.availMem >> 20, (memory.threshold + 1048575) >> 20,
                c.getNoBackupFilesDir().getUsableSpace() >> 20,
                battery.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY),battery.isCharging(),
                power.getCurrentThermalStatus(),memory.lowMemory,power.isPowerSaveMode(),Runtime.getRuntime().availableProcessors());
    }

    private static boolean safe(Context c, BooleanSupplier active, boolean media, boolean running) {
        if (!active.getAsBoolean() || !permitted(c) || !c.getSystemService(PowerManager.class).isInteractive()) return false;
        var state = resources(c);
        if (media) return state.fits(true,running);
        return !state.low() && state.available() > state.threshold()+768 && !state.saving() && state.thermal()<2;
    }

    private static Object call(Object target, String method, Class<?> type, Object value) throws Exception {
        return target.getClass().getMethod(method, type).invoke(target, value);
    }

    static void run(Context c, Path root, BooleanSupplier active) throws Exception {
        launch(c, root, active, null, null);
    }

    /** Internal entry only. No Intent or shell path can supply a session. */
    static void runMedia(Context c, BooleanSupplier active, MediaAdmission request, int workerUid,
                         byte[] proof, InputStream kernel, InputStream image, Runnable ready) throws Exception {
        Path root = c.getNoBackupFilesDir().toPath().resolve("media-staging");
        try (var ticket = request.consume(workerUid,proof,()->{
            try { RuntimeInputs.clearMedia(root); }
            catch (IOException failure) { throw new UncheckedIOException(failure); }
            return resources(c);
        })) {
            var approved = ticket.current();
            if (approved == null || ticket.keyEpoch()!=BrokerIdentity.epoch()) throw new SecurityException();
            runApproved(c,active,ticket,approved,kernel,image,ready,root);
        }
    }

    private static void runApproved(Context c, BooleanSupplier active, MediaAdmission.Ticket ticket,
                                    MediaChannel.Scope approved, InputStream kernel, InputStream image,
                                    Runnable ready, Path root) throws Exception {
        long identity = ticket.keyEpoch();
        var pair = BrokerIdentity.load();
        var session = new MediaChannel(approved,()->BrokerIdentity.epoch()==identity ? ticket.current() : null,pair.getPrivate(),android.os.SystemClock::elapsedRealtime,ticket.expires());
        try {
            if (!safe(c,active,true,false) || !session.valid() || !supported(c)) throw new SecurityException();
            java.nio.file.Files.createDirectory(root);
            try {
                RuntimeInputs.stageMedia(root,kernel,image,session,BrokerIdentity.publicHex(pair));
                launch(c,root,active,session,ready);
            } finally {
                RuntimeInputs.clearMedia(root);
            }
        } finally { session.revoke(); }
    }

    enum Probe { UNAVAILABLE, BOOT_ONLY, BOTH }

    // Pure configuration check: no VM, paths opened, enrollment or resource reservation.
    static Probe probe(Context c) {
        if (!supported(c)) return Probe.UNAVAILABLE;
        Probe result = Probe.UNAVAILABLE;
        try {
            Path root = c.getNoBackupFilesDir().toPath();
            prepare(c,root,NAME,false);
            result = Probe.BOOT_ONLY;
            prepare(c,root,MEDIA_NAME,true);
            return Probe.BOTH;
        } catch (Exception | LinkageError unavailable) { return result; }
    }

    private static final String MEDIA_NAME = "neron_media_offline";

    private static Object prepare(Context c, Path root, String name, boolean media) throws Exception {
        Class<?> managerType = Class.forName(PREFIX + "Manager");
        Class<?> custom = Class.forName(PREFIX + "CustomImageConfig");
        Class<?> config = Class.forName(PREFIX + "Config");
        Class<?> machine = Class.forName(PREFIX);
        // Resolve lifecycle and console methods before allocating anything that needs cleanup.
        managerType.getMethod("get",String.class);
        managerType.getMethod("create",String.class,config);
        managerType.getMethod("delete",String.class);
        machine.getField("STATUS_STOPPED").getInt(null);
        for (String method : new String[]{"run", "stop", "close", "getStatus", "getConfig"}) machine.getMethod(method);
        if (machine.getMethod("getConsoleOutput").getReturnType() != InputStream.class ||
                (media && machine.getMethod("getConsoleInput").getReturnType() != OutputStream.class))
            throw new NoSuchMethodException("AVF console");
        Object image = Class.forName(custom.getName()+"$Builder").getConstructor().newInstance();
        call(image,"setName",String.class,name);
        call(image,"setKernelPath",String.class,root.resolve("kernel").toString());
        call(image,"setInitrdPath",String.class,root.resolve("initrd").toString());
        call(image,"useNetwork",boolean.class,false);
        for (String param : PARAMS) call(image,"addParam",String.class,param);
        Object builder = Class.forName(config.getName()+"$Builder").getConstructor(Context.class).newInstance(c);
        call(builder,"setCustomImageConfig",custom,image.getClass().getMethod("build").invoke(image));
        call(builder,"setProtectedVm",boolean.class,false);
        call(builder,"setCpuTopology",int.class,config.getField("CPU_TOPOLOGY_ONE_CPU").getInt(null));
        call(builder,"setMemoryBytes",long.class,(media ? (long)MediaAdmission.RAM : 512L) << 20);
        call(builder,"setDebugLevel",int.class,config.getField("DEBUG_LEVEL_FULL").getInt(null));
        call(builder,"setVmOutputCaptured",boolean.class,true);
        if (media) call(builder,"setVmConsoleInputSupported",boolean.class,true);
        if (media && machine.getMethod("connectVsock", long.class).getReturnType() != ParcelFileDescriptor.class)
            throw new NoSuchMethodException("AVF vsock");
        Object spec = builder.getClass().getMethod("build").invoke(builder);
        AvfProfile.verify(spec,root,name,PARAMS,media);
        return spec;
    }

    private static AvfWeb.Link connect(Object vm) throws Exception {
        var socket = (ParcelFileDescriptor) call(vm, "connectVsock", long.class, AvfWeb.PORT);
        if (socket == null) throw new IOException("missing AVF stream");
        return new AvfWeb.Link() {
            @Override public InputStream request(int selector) throws IOException {
                try {
                    if (Os.write(socket.getFileDescriptor(), new byte[]{(byte) selector}, 0, 1) != 1)
                        throw new IOException("short probe");
                    return new ParcelFileDescriptor.AutoCloseInputStream(socket);
                } catch (ErrnoException error) { throw new IOException(error); }
            }

            @Override public void close() throws IOException {
                try { Os.shutdown(socket.getFileDescriptor(), OsConstants.SHUT_RDWR); }
                catch (ErrnoException ignored) {}
                finally { socket.close(); }
            }
        };
    }

    private static void launch(Context c, Path root, BooleanSupplier active, MediaChannel session, Runnable ready) throws Exception {
        boolean media = session != null;
        String name = media ? MEDIA_NAME : NAME;
        if (!safe(c,active,media,false) || !supported(c)) throw new SecurityException();
        Class<?> managerType = Class.forName(PREFIX + "Manager");
        Object manager = c.getSystemService(managerType);
        Class<?> config = Class.forName(PREFIX + "Config");
        Class<?> machine = Class.forName(PREFIX);
        Object spec = prepare(c,root,name,media);
        if (media && !session.valid()) throw new SecurityException();
        int stopped = machine.getField("STATUS_STOPPED").getInt(null);
        var status = machine.getMethod("getStatus");
        Object old = call(manager,"get",String.class,name);
        if (old != null) {
            if ((int)status.invoke(old) != stopped) throw new IOException("busy");
            call(manager,"delete",String.class,name);
        }
        if (!safe(c,active,media,false) || (media && !session.valid())) throw new SecurityException();
        Object vm = managerType.getMethod("create",String.class,config).invoke(manager,name,spec);
        try {
            AvfProfile.verify(machine.getMethod("getConfig").invoke(vm),root,name,PARAMS,media);
            if (!safe(c,active,media,false) || (media && !session.valid())) throw new SecurityException();
            machine.getMethod("run").invoke(vm);
            try (InputStream console = new BufferedInputStream((InputStream)machine.getMethod("getConsoleOutput").invoke(vm))) {
                if (media) {
                    try (OutputStream input = (OutputStream)machine.getMethod("getConsoleInput").invoke(vm)) {
                        var task = new FutureTask<Void>(() -> {
                            var failed = new java.util.concurrent.atomic.AtomicBoolean();
                            BooleanSupplier live = () -> session.valid() && safe(c, active, true, true);
                            session.run(console, input, () -> !failed.get() && live.getAsBoolean(), () -> {
                                if (AvfWeb.probe(() -> connect(vm), live) && live.getAsBoolean()) ready.run();
                                else failed.set(true);
                            });
                            if (failed.get()) throw new IOException("private media unavailable");
                            return null;
                        });
                        Thread worker = new Thread(task,"media-session");
                        worker.setDaemon(true);
                        worker.start();
                        try {
                            long end = android.os.SystemClock.elapsedRealtime() + 265000;
                            while (!task.isDone() && (int)status.invoke(vm) != stopped) {
                                if (android.os.SystemClock.elapsedRealtime() >= end) throw new IOException("media timeout");
                                Thread.sleep(100);
                            }
                            task.get(2, TimeUnit.SECONDS);
                            long shutdown = android.os.SystemClock.elapsedRealtime() + 5000;
                            while ((int)status.invoke(vm) != stopped) {
                                if (android.os.SystemClock.elapsedRealtime() >= shutdown) throw new IOException("shutdown timeout");
                                Thread.sleep(100);
                            }
                        } finally { session.revoke(); task.cancel(true); }
                    }
                    return;
                }
                var marker = new FutureTask<Boolean>(() -> {
                    int hit = 0;
                    for (int i = 0; i < 2097152; i++) {
                        int ch = console.read();
                        if (ch == -1) break;
                        hit = ch == READY.charAt(hit) ? hit + 1 : 0;
                        if (hit == READY.length()) return true;
                    }
                    return false;
                });
                new Thread(marker,"boot-marker").start();
                long deadline = android.os.SystemClock.elapsedRealtime() + 35000;
                while ((int)status.invoke(vm) != stopped) {
                    if (!safe(c,active,media,false) || android.os.SystemClock.elapsedRealtime() >= deadline) throw new IOException("cancelled");
                    Thread.sleep(150);
                }
                if (!marker.get(2,TimeUnit.SECONDS)) throw new IOException("missing marker");
            }
        } finally {
            try {
                try {
                    if ((int)status.invoke(vm) != stopped) machine.getMethod("stop").invoke(vm);
                } finally { machine.getMethod("close").invoke(vm); }
            }
            finally { call(manager,"delete",String.class,name); }
        }
    }
}
