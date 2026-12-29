package net.skynes.neronos.avatar;

import android.os.SystemClock;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

/** Optional debug adapter. Neither audio nor conversation text crosses the JNI boundary. */
final class MirrorPlayback implements AutoCloseable {
    record Phone(float raised, float swipe) {}

    private MascotSession session;
    private WarudoBridge warudo;
    private long time, turn;
    private Phone phone;
    private boolean speaking, paused, active;

    MirrorPlayback(AvatarState.Mode mode, boolean firstVisit, android.content.Context context) {
        try {
            session = new MascotSession();
            warudo = new WarudoBridge(context);
            if (firstVisit && mode == AvatarState.Mode.IDLE) play("scroll");
            else mode(mode);
        } catch (LinkageError | RuntimeException failure) {
            Log.w("MirrorPlayback", "Native scene unavailable", failure);
            close();
        }
    }

    void mode(AvatarState.Mode mode) {
        if (mode == AvatarState.Mode.PAUSED) {
            send("{\"op\":\"pause\"}");
            return;
        }
        if (paused) send("{\"op\":\"resume\"}");
        if (mode == AvatarState.Mode.LISTENING) play("address");
        else if (mode != AvatarState.Mode.IDLE || speaking) stop();
    }

    void tap() {
        if (!paused && !speaking) play(phone == null ? "scroll" : "address");
    }

    void started() {
        if (paused) return;
        if (!active || phone != null) play("address");
        send("{\"op\":\"speechStart\",\"turn\":" + turn + "}");
    }

    void ended() {
        if (speaking) send("{\"op\":\"speechEnd\",\"turn\":" + turn + "}");
        if (warudo != null) warudo.action("scroll");
    }

    void stop() {
        if (warudo != null) warudo.action("scroll");
        send("{\"op\":\"stop\"}");
    }

    private void play(String action) {
        time = SystemClock.uptimeMillis();
        if (warudo != null) warudo.action(action.equals("address") ? "address" : "scroll");
        send("{\"op\":\"play\",\"action\":\"" + action + "\"}");
    }

    Phone frame(long now) {
        if (active && now > time) {
            long delta = Math.min(Integer.MAX_VALUE, now - time);
            time = now;
            send("{\"op\":\"tick\",\"ms\":" + delta + "}");
        }
        return phone;
    }

    private void send(String command) {
        if (session == null) return;
        try {
            JSONObject frame = new JSONObject(session.send(command));
            turn = frame.getLong("turn");
            paused = frame.getBoolean("paused");
            speaking = frame.getBoolean("speaking");
            active = !frame.isNull("action");
            phone = null;
            if ("leftHand".equals(frame.optString("phone"))) {
                JSONObject clip = frame.getJSONObject("clip");
                float t = clip.getInt("elapsedMs") / (float) clip.getInt("durationMs");
                boolean lowering = "lower".equals(clip.getString("name"));
                float raised = lowering ? 1 - t * t * (3 - 2 * t) : 1;
                float swipe = lowering ? 0 : (float) Math.max(0, Math.sin(4 * Math.PI * t));
                phone = new Phone(raised, swipe);
            }
        } catch (JSONException | RuntimeException | LinkageError failure) {
            Log.w("MirrorPlayback", "Discarding invalid scene frame", failure);
            close();
        }
    }

    @Override public void close() {
        if (session != null) session.close();
        session = null;
        if (warudo != null) warudo.close();
        warudo = null;
        active = false;
        phone = null;
    }
}
