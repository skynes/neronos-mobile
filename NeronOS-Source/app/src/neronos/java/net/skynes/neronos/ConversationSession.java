package net.skynes.neronos;

import com.google.gson.JsonObject;

import java.util.Base64;
import java.util.Locale;
import java.util.UUID;

import static net.skynes.neronos.ModelRouter.Route;

/** UI-thread state. Only the exact visible draft can be sent once per confirmation.
 * Retain its request ID on cancellation or a lost response, never the camera bytes. */
final class ConversationSession {
    record Draft(String id, String text, Route route, String previousId, UUID frameId) {
        @Override public String toString() { return route.name(); }
        String path() { return route.name().toLowerCase(Locale.ROOT); }

        JsonObject body(byte[] jpeg) {
            if ((jpeg != null) != (frameId != null) || jpeg != null && (jpeg.length == 0 || jpeg.length > 524288)) {
                throw new IllegalArgumentException();
            }
            JsonObject json = new JsonObject();
            json.addProperty("version", 1);
            json.addProperty("requestId", id);
            json.addProperty("text", text);
            if (previousId != null) json.addProperty("previousRequestId", previousId);
            if (jpeg != null) json.addProperty("imageBase64", Base64.getEncoder().encodeToString(jpeg));
            return json;
        }
    }

    private Draft previous, retry, visible, active;

    Draft review(String input, UUID frameId) {
        return review(input, frameId, false);
    }

    Draft review(String input, UUID frameId, boolean screen) {
        if (active != null) throw new IllegalStateException();
        String text = input.strip();
        if (text.isEmpty() || text.length() > 2000) throw new IllegalArgumentException();
        Route route = screen && frameId == null ? Route.CHAT
                : ModelRouter.route(text, frameId != null, previous == null ? null : previous.route);
        if (route == Route.VISION && frameId == null) throw new IllegalArgumentException();
        String parent = previous != null && route == previous.route && route != Route.VISION ? previous.id : null;
        if (retry != null && retry.route == route && retry.text.equals(text) && java.util.Objects.equals(frameId, retry.frameId)) {
            return visible = retry;
        }
        return visible = new Draft(UUID.randomUUID().toString(), text, route, parent, frameId);
    }

    boolean approve(Draft draft, UUID frameId) {
        if (draft == null || draft != visible || !java.util.Objects.equals(draft.frameId, frameId)) return false;
        active = retry = visible;
        visible = null;
        return true;
    }

    boolean complete(Draft draft) {
        if (active == null || draft != active) return false;
        previous = active;
        retry = active = null;
        return true;
    }

    void cancel() { visible = active = null; }
    boolean uncertainPicture() { return active != null && active.frameId != null; }
    void rejected() { cancel(); retry = null; }
    void clear() { cancel(); previous = retry = null; }
}
