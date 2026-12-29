package com.f2p.neron.classes.device;

import java.io.IOException;
import net.skynes.neronos.McpJournal;

final class OsWorkerSession {
    final McpJournal.RemoteSessions chats = new McpJournal.RemoteSessions();
    final McpJournal.Session legacyCalls = new McpJournal.Session();
    private final java.util.ArrayDeque<com.google.gson.JsonObject> failures = new java.util.ArrayDeque<>();

    private synchronized void failed(String code) {
        if (failures.size() == 8) failures.removeFirst();
        var event = new com.google.gson.JsonObject();
        event.addProperty("time_ms", System.currentTimeMillis());
        event.addProperty("code", code);
        failures.addLast(event);
    }

    synchronized com.google.gson.JsonArray events() {
        var result = new com.google.gson.JsonArray();
        failures.forEach(result::add);
        return result;
    }
    final PhonePeer peer = new PhonePeer();
    final net.skynes.neronos.bridge.MediaWorker.Lifetime media;
    final OsRegistration.State linked;
    final java.util.concurrent.atomic.AtomicReference<OsRegistration.Proposal> offered = new java.util.concurrent.atomic.AtomicReference<>();
    private int retryMillis = 1000;
    private volatile boolean compact;

    boolean compactCatalog() { return compact; }
    private String presenceToken;
    private volatile long backgroundUntil;
    private volatile String backgroundGrant;

    void authorizeBackground(String grant) {
        backgroundUntil = 0;
        backgroundGrant = grant;
    }

    boolean backgroundAllowed(android.content.Context app) {
        String grant = backgroundGrant;
        return grant != null && android.os.SystemClock.elapsedRealtime() < backgroundUntil
                && RemoteAccess.level(app) == RemoteAccess.Level.FULL
                && grant.equals(RemoteAccess.grant(app, "volume.step"));
    }

    void setPresenceToken(String token) {
        presenceToken = token != null && token.matches("[A-Za-z0-9_-]{43}") ? token : null;
    }

    void revokeMedia() {
        peer.closeMedia();
        var step = offered.get();
        if (step != null && OsRegistration.MEDIA.equals(step.capability())) offered.compareAndSet(step, null);
        media.revoke();
    }

    int locked(OsRegistration client) {
        revokeMedia();
        try {
            if (!linked.equals(client.cached())) return -1;
            if (presenceToken == null) return 5000;
            long started = android.os.SystemClock.elapsedRealtime();
            client.presence(linked, presenceToken);
            backgroundUntil = started + 45000;
            retryMillis = 1000;
            return 12000;
        } catch (OsRegistration.Rejected rejected) {
            backgroundUntil = 0;
            if (rejected.stale) return -1;
            if (!rejected.retryable) presenceToken = null;
        } catch (IOException offline) {
            return Math.min(12000, backoff());
        }
        return 5000;
    }

    OsWorkerSession(OsRegistration.State linked) {
        if (!linked.linked()) throw new IllegalArgumentException();
        this.linked = linked;
        media = new net.skynes.neronos.bridge.MediaWorker.Lifetime(linked.device(),linked.binding());
    }

    private int stopped(String reason) {
        if ("userdebug".equals(android.os.Build.TYPE)) android.util.Log.w("NeronWorker", "Stopped: " + reason);
        return -1;
    }

    int next(OsRegistration client, OsRegistration.Reader reader) {
        backgroundUntil = 0;
        try {
            if (!linked.equals(client.cached())) { media.close(); return stopped("registration_changed"); }
            client.pollWorker(linked, reader);
            retryMillis = 1000;
            return 250;
        } catch (OsRegistration.CatalogRejected rejected) {
            revokeMedia();
            if (compact) return stopped("compact_catalog_rejected");
            compact = true;
            peer.rotate();
            failed("catalog_compatibility");
            if ("userdebug".equals(android.os.Build.TYPE)) android.util.Log.i("NeronWorker", "Sync rejected; using compact catalog");
            return backoff();
        } catch (OsRegistration.Rejected error) {
            revokeMedia();
            failed("server_rejected");
            if (!error.retryable) return stopped(error.code);
        } catch (OsPlatform.Deferred error) {
            revokeMedia();
            failed("not_ready");
            if (error.requirement != OsPlatform.Requirement.INTERNET
                    && error.requirement != OsPlatform.Requirement.UNLOCK) return stopped(error.requirement.name());
        } catch (IOException offline) {
            revokeMedia();
            failed("transport_error");
            return backoff();
        } catch (Exception denied) {
            media.close();
            failed("worker_error");
            return stopped(denied.getClass().getSimpleName());
        }
        return backoff();
    }

    private int backoff() {
        int delay = retryMillis;
        retryMillis = Math.min(60000, delay * 2);
        return delay;
    }
}
