package net.skynes.neronos;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.IBinder;
import net.skynes.neronos.bridge.BridgePolicy;
import net.skynes.neronos.bridge.BridgeV2;
import net.skynes.neronos.bridge.INeronSystemV2;
import java.io.IOException;
import java.util.HashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public final class ApkInstallJob extends JobService {
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private final HashMap<String, Future<?>> running = new HashMap<>();

    static boolean enqueue(Context context, AppSearch.Item item, String id) {
        if (item == null || !item.backgroundApk() || !AgentInstaller.automatic()
                || !context.getPackageManager().canRequestPackageInstalls()) return false;
        var extras = new Bundle();
        extras.putString("id", id);
        extras.putString("package", item.packageName());
        extras.putString("candidate", StoreOperations.remember(item));
        StoreOperations.update(context, id, item.packageName(), "downloading");
        try {
            var scheduler = context.getSystemService(JobScheduler.class).forNamespace("apk-" + id);
            var job = new JobInfo.Builder(1, new ComponentName(context, ApkInstallJob.class))
                    .setTransientExtras(extras).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setExpedited(true).build();
            if (scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS) return true;
        } catch (IllegalStateException | IllegalArgumentException | SecurityException unavailable) { }
        StoreOperations.update(context, id, item.packageName(), "failed");
        return false;
    }

    @Override public boolean onStartJob(JobParameters params) {
        var extras = params.getTransientExtras();
        String id = extras.getString("id");
        if (id == null || running.containsKey(id)) return false;
        running.put(id, worker.submit(() -> {
            try {
                var item = StoreOperations.take(extras.getString("candidate"));
                if (!item.backgroundApk() || !item.packageName().equals(extras.getString("package"))) throw new IOException();
                install(item, id);
            } catch (InterruptedException cancelled) {
                StoreOperations.cancelDownload(this, id);
            } catch (Exception unavailable) {
                if (!Thread.currentThread().isInterrupted()) StoreOperations.update(this, id, extras.getString("package"), "failed");
            } finally {
                getMainExecutor().execute(() -> {
                    if (running.remove(id) != null) jobFinished(params, false);
                });
            }
        }));
        return true;
    }

    private void install(AppSearch.Item item, String id) throws Exception {
        if (!SystemLink.INSTANCE.trusted(this)) throw new IOException();
        try {
            getPackageManager().getPackageInfo(item.packageName(), 0);
            StoreOperations.update(this, id, item.packageName(), "already_installed");
            return;
        } catch (PackageManager.NameNotFoundException absent) { }
        var target = new ComponentName(BridgePolicy.SYSTEM, BridgePolicy.SERVICE);
        var ready = new CompletableFuture<INeronSystemV2>();
        var connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                if (target.equals(name)) ready.complete(INeronSystemV2.Stub.asInterface(binder));
            }
            @Override public void onServiceDisconnected(ComponentName name) { ready.cancel(false); }
        };
        if (!bindService(new Intent(BridgeV2.ACTION_BIND).setComponent(target), connection, BIND_AUTO_CREATE)) {
            throw new IOException();
        }
        try {
            var service = ready.get(10, TimeUnit.SECONDS);
            if (!SystemLink.INSTANCE.trusted(this) || service.getProtocol() != INeronSystemV2.PROTOCOL
                    || !service.automaticApkInstall()) throw new IOException();
            var request = StoreOperations.CATALOG.resolve(item);
            if (!item.packageName().equals(request.expected())) throw new IOException();
            AgentInstaller.runBackground(this, request, id, service);
        } finally {
            unbindService(connection);
        }
    }

    @Override public boolean onStopJob(JobParameters params) {
        var extras = params.getTransientExtras();
        String id = extras.getString("id");
        var task = running.remove(id);
        if (task != null) {
            task.cancel(true);
            StoreOperations.cancelDownload(this, id);
        }
        return false;
    }

    @Override public void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
