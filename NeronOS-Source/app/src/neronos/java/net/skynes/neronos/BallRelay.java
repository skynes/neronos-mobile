package net.skynes.neronos;

import com.google.gson.JsonParser;
import net.skynes.neronos.avatar.MascotSession;

final class BallRelay implements AutoCloseable {
    enum Phase { toPrimary, primary, toCompanion, companion, shoot }

    private final MascotSession session = new MascotSession();
    private Phase phase;
    private long started;
    private int duration;

    static BallRelay open(long now) {
        if (!com.f2p.neron.BuildConfig.CHARACTER_RUNTIME) return null;
        BallRelay relay = null;
        try {
            relay = new BallRelay();
            relay.command("{\"op\":\"relay\"}", now);
            return relay;
        } catch (LinkageError | RuntimeException unavailable) {
            if (relay != null) relay.close();
            return null;
        }
    }

    private void command(String request, long now) {
        var state = JsonParser.parseString(session.send(request)).getAsJsonObject().getAsJsonObject("relay");
        phase = Phase.valueOf(state.get("phase").getAsString());
        duration = state.get("remaining").getAsInt();
        started = now;
    }

    Phase phase() { return phase; }

    float progress(long now) {
        return duration == 0 ? 1 : Math.min(1f, (now - started) / (float) duration);
    }

    void advance(long now) {
        if (now - started >= duration && phase != Phase.shoot)
            command("{\"op\":\"tick\",\"ms\":" + duration + "}", now);
    }

    @Override public void close() { session.close(); }
}
