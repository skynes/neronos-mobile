package com.f2p.neron.classes.device;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Process;
import android.os.UserManager;
import java.util.UUID;
import net.skynes.neronos.lanmcp.LanService;

public final class RemoteAccess extends ContentProvider {
    private static String epoch(Context context) {
        UserManager users = context.getSystemService(UserManager.class);
        if (users == null || !users.isSystemUser() || !users.isUserUnlocked()) return null;
        return context.getSharedPreferences("remote_control", Context.MODE_PRIVATE).getString("epoch", null);
    }

    public static boolean enabled(Context context) {
        return epoch(context) != null;
    }

    public enum Level {
        ASK, BASIC, STANDARD, EXTENDED, FULL;

        boolean automatic(String capability) {
            return switch (capability) {
                case "volume.step", "brightness.step" -> this != ASK;
                case "rotation.set", "screen_timeout.set" -> this == EXTENDED || this == FULL;
                default -> false;
            };
        }
    }

    public static Level level(Context context) {
        if (!enabled(context)) return Level.ASK;
        var prefs = context.getSharedPreferences("remote_control", Context.MODE_PRIVATE);
        if (prefs.contains("full_grant")) return Level.FULL;
        try { return Level.valueOf(prefs.getString("level", "ASK")); }
        catch (IllegalArgumentException invalid) { return Level.ASK; }
    }

    static synchronized String grant(Context context, String capability) {
        if (!level(context).automatic(capability)) return null;
        return activeGrant(context);
    }

    static synchronized String fullGrant(Context context) {
        return level(context) == Level.FULL ? activeGrant(context) : null;
    }

    static String handsGrant(Context context) {
        Level level = level(context);
        return level == Level.EXTENDED || level == Level.FULL ? activeGrant(context) : null;
    }

    private static String activeGrant(Context context) {
        var prefs = context.getSharedPreferences("remote_control", Context.MODE_PRIVATE);
        return prefs.getString("grant", prefs.getString("full_grant", null));
    }

    public static synchronized void setLevel(Context context, Level level) {
        if (!enabled(context) || level == level(context)) return;
        net.skynes.neronos.lanmcp.TrustedPc.revoke(context, null);
        context.stopService(new Intent(context, LanService.class));
        HandsRecipe.clear(context);
        AgentJobs.revoke(context);
        VpnPool.forget();
        context.getSharedPreferences("remote_control", Context.MODE_PRIVATE).edit()
                .remove(NeronAuth.PROOF).remove("full_grant").putString("level", level.name())
                .putString("grant", level == Level.ASK ? null : UUID.randomUUID().toString()).commit();
        OsWorkerService.refreshMode(context);
    }

    public static synchronized void setEnabled(Context context, boolean allow) {
        if (allow && !context.getSystemService(UserManager.class).isSystemUser()) return;
        if (!allow || !enabled(context)) {
            net.skynes.neronos.lanmcp.TrustedPc.revoke(context, null);
            AgentJobs.revoke(context);
            VpnPool.forget();
            context.getSharedPreferences(HandsScenario.STORE, Context.MODE_PRIVATE).edit().clear().commit();
            HandsRecipe.clear(context);
            context.getSharedPreferences("remote_control", Context.MODE_PRIVATE).edit()
                    .remove(NeronAuth.PROOF).remove("full_grant").remove("level").remove("grant")
                    .putString("epoch", allow ? UUID.randomUUID().toString() : null).commit();
        }
        if (allow && !OsPlatform.LOCAL) {
            Context app = context.getApplicationContext();
            String grant = epoch(app);
            if (grant == null) return;
            OsPlatform.WORKER.execute(() -> {
                try {
                    var linked = OsPlatform.client(app).cached();
                    if (linked == null || !linked.linked()) return;
                    app.getMainExecutor().execute(() -> {
                        if (grant.equals(epoch(app))) OsWorkerService.start(app, linked);
                    });
                } catch (java.io.IOException unavailable) { return; }
            });
        } else if (!allow) {
            OsWorkerService.stop(context);
            context.stopService(new Intent(context, LanService.class));
        }
    }

    @Override public boolean onCreate() { return true; }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        String endpoint = "content://net.skynes.neronos.remote/media-v1";
        boolean media = endpoint.equals(uri.toString()) || (endpoint + "/" + MediaPack.Part.IMAGE.sha).equals(uri.toString());
        var path = uri.getPathSegments();
        boolean computer = path.size() == 2 && java.util.Set.of("adb-request", "adb-status", "adb-cancel").contains(path.get(0));
        if (Binder.getCallingUid() != Process.SHELL_UID || (!media && !computer && !"/state".equals(uri.getPath()))) throw new SecurityException();
        long identity = Binder.clearCallingIdentity();
        try {
            if (computer) {
                var response = new MatrixCursor(new String[]{"access"});
                response.addRow(new Object[]{net.skynes.neronos.lanmcp.TrustedPc.query(getContext(), path.get(0), path.get(1))});
                return response;
            }
            if (media) {
                MatrixCursor status = new MatrixCursor(new String[]{"pack"});
                status.addRow(new Object[]{OsMediaDelivery.state(getContext()).name()});
                return status;
            }
            MatrixCursor result = new MatrixCursor(new String[]{"epoch"});
            String value = epoch(getContext());
            result.addRow(new Object[]{value == null ? "off" : value});
            return result;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String where, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String where, String[] args) { throw new UnsupportedOperationException(); }
}
