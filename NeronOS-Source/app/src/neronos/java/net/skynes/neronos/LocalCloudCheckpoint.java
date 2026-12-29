package net.skynes.neronos;

import java.util.Objects;
import java.util.UUID;

import static net.skynes.neronos.ModelRouter.Route;

/**
 * In-memory state machine for one approved Cloud/Local request. It prevents a
 * network failure from being mistaken for a second user approval or a second
 * Cloud submission. No prompt, image or token is persisted by this class.
 */
final class LocalCloudCheckpoint {
    enum Stage { REVIEWED, CLOUD_SUBMITTED, CLOUD_NETWORK_FAILURE, LOCAL_RUNNING, COMPLETED, FAILED, CANCELLED }

    private final String requestId;
    private final Route route;
    private final boolean imageAttached;
    private final Stage stage;

    private LocalCloudCheckpoint(String requestId, Route route, boolean imageAttached, Stage stage) {
        this.requestId = Objects.requireNonNull(requestId, "requestId");
        this.route = Objects.requireNonNull(route, "route");
        this.imageAttached = imageAttached;
        this.stage = Objects.requireNonNull(stage, "stage");
    }

    static LocalCloudCheckpoint reviewed(ConversationSession.Draft draft) {
        Objects.requireNonNull(draft, "draft");
        return new LocalCloudCheckpoint(draft.id(), draft.route(), draft.frameId() != null, Stage.REVIEWED);
    }

    String requestId() { return requestId; }
    Route route() { return route; }
    boolean imageAttached() { return imageAttached; }
    Stage stage() { return stage; }

    LocalCloudCheckpoint cloudSubmitted() {
        require(Stage.REVIEWED);
        return next(Stage.CLOUD_SUBMITTED);
    }

    LocalCloudCheckpoint cloudNetworkFailure() {
        require(Stage.CLOUD_SUBMITTED);
        return next(Stage.CLOUD_NETWORK_FAILURE);
    }

    LocalCloudCheckpoint localStarted() {
        if (stage != Stage.REVIEWED && stage != Stage.CLOUD_NETWORK_FAILURE) {
            throw new IllegalStateException("local fallback is not available from " + stage);
        }
        if (route != Route.CHAT || imageAttached) throw new IllegalStateException("only text chat can fall back locally");
        return next(Stage.LOCAL_RUNNING);
    }

    LocalCloudCheckpoint completed() {
        if (stage != Stage.LOCAL_RUNNING && stage != Stage.CLOUD_SUBMITTED) {
            throw new IllegalStateException("cannot complete from " + stage);
        }
        return next(Stage.COMPLETED);
    }

    LocalCloudCheckpoint failed() {
        if (stage == Stage.COMPLETED || stage == Stage.CANCELLED) throw new IllegalStateException("terminal checkpoint");
        return next(Stage.FAILED);
    }

    LocalCloudCheckpoint cancelled() {
        if (stage == Stage.COMPLETED) throw new IllegalStateException("completed checkpoint");
        return next(Stage.CANCELLED);
    }

    private LocalCloudCheckpoint next(Stage next) {
        return new LocalCloudCheckpoint(requestId, route, imageAttached, next);
    }

    private void require(Stage expected) {
        if (stage != expected) throw new IllegalStateException("expected " + expected + ", got " + stage);
    }
}
