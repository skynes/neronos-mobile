package com.f2p.neron.classes.device;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import net.skynes.neronos.bridge.IOsEnrollment;
import net.skynes.neronos.McpJournal;
import net.skynes.neronos.bridge.MediaWorker;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Objects;

/** OS identity is independent of the Android app pairing, browser session and cloud grants.
 * All operations, including reading the local cache, run on the one OS worker. */
final class OsRegistration {
    private static final String UUID = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final String SECRET = "[A-Za-z0-9_-]{43}";
    private static final String LABEL = "Neron • [0-9a-f]{8}";

    record State(String device, String binding, String label, boolean pending) {
        boolean linked() { return binding != null && !pending; }
    }

    /** Exists only during this foreground login. No lifecycle state, URL or database contains
     * the poll secret or code. Losing this object requires starting a new login. */
    static final class Login {
        private final State before;
        private final String challenge, secret, code;
        final String label;
        final Instant expires;

        private Login(State before, String challenge, String secret, String code, String label, Instant expires) {
            this.before = before;
            this.challenge = challenge;
            this.secret = secret;
            this.code = code;
            this.label = label;
            this.expires = expires;
        }

        String browserUrl() { return OsPlatform.origin() + "/neronos-link#" + challenge; }
        String fingerprint() { return challenge.substring(0, 8); }
        boolean approved() { return code != null; }
    }

    interface Store {
        String read() throws IOException;
        void write(String json) throws IOException;
    }

    interface Proof { byte[] sign(IOsEnrollment service) throws Exception; }
    interface Signer { byte[] request(Proof proof) throws Exception; }
    interface Transport { DeviceSession.Response post(String route, byte[] body) throws IOException; }

    static final class CatalogRejected extends IOException {}

    static final class Rejected extends IOException {
        final int status;
        final String code;
        final boolean retryable;
        final boolean stale;
        final boolean conflict;
        Rejected(int status, String body) throws IOException {
            this.status = status;
            JsonObject data = parse(body, false);
            code = text(data, "code", "OS_[A-Z_]{1,60}");
            retryable = status >= 500 || status == 429 || code.equals("OS_WORKER_UNAVAILABLE")
                    || code.equals("OS_CHALLENGE_INVALID");
            stale = status == 409 && code.equals("OS_BINDING_INVALID");
            conflict = status == 409 && code.equals("OS_REGISTRATION_CONFLICT");
        }
    }

    private final Store store;
    private final Signer signer;
    private final Transport transport;

    OsRegistration(Store store, Signer signer, Transport transport) {
        this.store = store;
        this.signer = signer;
        this.transport = transport;
    }

    State cached() throws IOException {
        String value = store.read();
        if (value == null) return null;
        JsonObject data = parse(value, true);
        boolean pending = flag(data, "pending");
        data.remove("pending");
        return state(data, null, pending);
    }

    private State save(State state) throws IOException {
        JsonObject data = MobileProtocol.request();
        data.addProperty("deviceId", state.device);
        data.addProperty("bindingId", state.binding);
        data.addProperty("accountLabel", state.label);
        data.addProperty("pending", state.pending);
        store.write(data.toString());
        return state;
    }

    /** Boot work never starts a login, nor repeats registration once the public ID is durable. */
    State synchronize(boolean refresh) throws Exception {
        State current = cached();
        if (current == null) {
            String challenge = challenge("register", null);
            return save(state(post("register", signer.request(api -> api.registration(challenge))), null, false));
        }
        if (current.pending) {
            try {
                JsonObject reply = post("logout", signer.request(api -> api.logout(current.device, current.binding)));
                require(reply.size() == 2 && flag(reply, "revoked"));
                return save(new State(current.device, null, null, false));
            } catch (Rejected error) {
                if (!error.stale) throw error;
                // A lost reply or a newer account. Never sign a logout for the new binding.
            }
        } else if (!refresh) return current;
        String challenge = challenge("status", current);
        State actual = state(post("status", signer.request(api -> api.status(challenge, current.device))),
                current.device, false);
        require(!current.pending || !current.binding.equals(actual.binding));
        return save(actual);
    }

    void refreshAppVersion() throws Exception {
        State current = cached();
        if (current == null || current.pending) return;
        String nonce = challenge("register", null);
        byte[] proof = signer.request(api -> api.registration(nonce));
        save(state(post("register", proof), current.device, false));
    }

    void syncProfile() throws Exception {
        State current = synchronize(false);
        if (!current.linked()) return;
        String nonce = challenge("status", current);
        byte[] proof = signer.request(api -> api.profile(nonce, current.device, current.binding));
        save(state(post("status", proof), current.device, false));
    }

    /** Persist the revocation intent before any network or service call. */
    State requestLogout(State shown) throws IOException {
        require(shown != null && shown.linked() && shown.equals(cached()));
        return save(new State(shown.device, shown.binding, null, true));
    }

    Login start(State shown) throws Exception {
        require(shown != null && !shown.pending && shown.equals(cached()));
        String challenge = challenge("bind", shown);
        JsonObject reply = post("start", signer.request(api -> api.start(challenge, shown.device, shown.binding)));
        require(reply.size() == 3);
        return new Login(shown, challenge, text(reply, "pollSecret", SECRET), null, null, expiry(reply));
    }

    Login poll(Login login) throws IOException {
        validate(login, false);
        JsonObject body = MobileProtocol.request();
        body.addProperty("challenge", login.challenge);
        body.addProperty("pollSecret", login.secret);
        JsonObject reply = post("poll", bytes(body));
        Instant expires = expiry(reply);
        require(!expires.isAfter(login.expires));
        if (!flag(reply, "authorized")) {
            require(reply.size() == 3);
            return login;
        }
        require(reply.size() == 5);
        return new Login(login.before, login.challenge, null, text(reply, "code", SECRET),
                text(reply, "accountLabel", LABEL), expires);
    }

    /** Called exclusively after the second, native confirmation. Never retry a bind blindly. */
    State confirm(Login login) throws Exception {
        validate(login, true);
        State before = login.before;
        byte[] signed = signer.request(api -> api.bind(login.challenge, before.device, before.binding, login.code));
        try {
            State result = state(post("bind", signed), before.device, false);
            require(login.label.equals(result.label) && !Objects.equals(before.binding, result.binding));
            return save(result);
        } catch (IOException uncertain) {
            State actual = synchronize(true);
            if (login.label.equals(actual.label) && !Objects.equals(actual.binding, before.binding)) return actual;
            throw uncertain;
        }
    }

    private void validate(Login login, boolean approved) throws IOException {
        require(login != null && login.approved() == approved && login.expires.isAfter(Instant.now())
                && login.before.equals(cached()));
    }

    static final String MEDIA = "media.offline";
    record Proposal(String id, String token, String capability, String direction, Instant expires) {
        boolean live() { return expires.isAfter(Instant.now()); }
        @Override public String toString() { return capability; }
    }

    interface Reader {
        JsonObject read(String capability) throws IOException;
        default McpJournal beginCall(String capability, String agentSession, String chatTag) { return null; }
        default JsonObject inspect(String capability, String selection) throws IOException { throw new IOException(); }
        default boolean present(Proposal step) throws IOException { return false; }
        default boolean automatic(String capability) { return false; }
        default void execute(Proposal step) throws IOException { throw new IOException(); }
        default void cancel(String request) {}
    }

    private JsonObject ticket(State shown, Proposal step) throws IOException {
        require(shown.linked() && shown.equals(cached()));
        JsonObject input = MobileProtocol.request();
        input.addProperty("deviceId", shown.device);
        input.addProperty("bindingId", shown.binding);
        input.addProperty("requestId", step.id);
        input.addProperty("resultToken", step.token);
        return input;
    }

    void finish(State shown, Proposal step, String phase) throws IOException {
        require(phase.matches("done|failed|denied|unknown") || MEDIA.equals(step.capability()) && phase.equals("stopped"));
        JsonObject input = ticket(shown, step);
        input.addProperty("phase", phase);
        JsonObject reply = post("worker/finish", bytes(input));
        require(reply.size() == 2 && flag(reply, "accepted"));
    }

    void claim(State shown, Proposal step) throws IOException {
        require(step.live());
        JsonObject input = ticket(shown, step);
        input.addProperty("capability", step.capability);
        input.addProperty("direction", step.direction);
        JsonObject reply = post("worker/claim", bytes(input));
        require(reply.size() == 2 && flag(reply, "accepted") && step.live() && shown.equals(cached()));
    }

    void presence(State shown, String token) throws IOException {
        require(shown.linked() && shown.equals(cached()) && token.matches(SECRET));
        JsonObject body = MobileProtocol.request();
        body.addProperty("deviceId", shown.device);
        body.addProperty("bindingId", shown.binding);
        body.addProperty("presenceToken", token);
        JsonObject reply = post("worker/presence", bytes(body));
        require(reply.size() == 2 && flag(reply, "accepted"));
    }

    void pollWorker(State shown, Reader reader) throws Exception {
        require(shown.linked() && shown.equals(cached()));
        String nonce = challenge("worker", shown);
        JsonObject job = post("worker", signer.request(api -> api.worker(nonce, shown.device, shown.binding)));
        if (job.size() == 1) return;
        require(nonce.equals(text(job, "challenge", SECRET)));
        require(shown.binding.equals(text(job, "bindingId", UUID)));
        if (job.has("cancelId")) {
            require(job.size() == 4 && shown.equals(cached()));
            reader.cancel(text(job, "cancelId", UUID));
            return;
        }
        String resultToken = text(job, "resultToken", SECRET);
        String capability = text(job, "capability",
                "device[.](battery|storage|time|date|info|name)|(network|worker|messenger)[.]status|settings[.]read|(volume|brightness)[.]step|(rotation|screen_timeout)[.]set|hands[.](status|open|observe|read|screenshot|tap|swipe|input|back|close)|mcp[.](sync|call)|media[.]offline");
        String request = text(job, "requestId", UUID);
        Instant deadline = expiry(job);
        boolean proposal = MEDIA.equals(capability) || capability.endsWith(".step") || capability.endsWith(".set");
        boolean inspect = switch (capability) {
            case "device.info", "device.name", "network.status", "worker.status", "messenger.status", "settings.read" -> true;
            default -> false;
        };
        boolean hands = capability.startsWith("hands.") || capability.startsWith("mcp.");
        boolean selection = hands || capability.equals("settings.read") || capability.equals("messenger.status");
        String agentSession = !capability.startsWith("mcp.") && job.has("agentSession")
                ? text(job, "agentSession", "[a-f0-9]{32}") : null;
        String chatTag = !capability.startsWith("mcp.") && job.has("chatTag")
                ? text(job, "chatTag", "[a-f0-9]{16}") : null;
        require(job.size() == (proposal || selection ? 8 : 7) + (agentSession == null ? 0 : 1)
                + (chatTag == null ? 0 : 1) && shown.equals(cached()));
        require(!deadline.isAfter(Instant.now().plusSeconds(proposal ? 45 : 6)));
        JsonObject data;
        Proposal automatic = null;
        try (var log = capability.startsWith("mcp.") ? null : reader.beginCall(capability, agentSession, chatTag)) {
            if (proposal) {
                String direction = text(job, "direction", switch (capability) {
                    case MEDIA -> "offline";
                    case "rotation.set" -> "on|off";
                    case "screen_timeout.set" -> "60000";
                    default -> "up|down";
                });
                Proposal step = new Proposal(request, resultToken, capability, direction, deadline);
                data = new JsonObject();
                if (!MEDIA.equals(capability) && reader.automatic(capability)) {
                    automatic = step;
                    data.addProperty("status", "pending_execution");
                } else data.addProperty("status", reader.present(step) ? "pending_confirmation" : "blocked");
            } else if (hands) {
                require(deadline.isAfter(Instant.now().plusSeconds(2)));
                data = reader.inspect(capability, text(job, "selection", ".{1,2048}"));
            } else if (inspect) {
                data = reader.inspect(capability, selection ? text(job, "selection", "[a-z_,]{1,192}") : null);
            } else data = reader.read(capability);
            if (log != null) log.result(data);
        }
        require(data != null && deadline.isAfter(Instant.now()) && shown.equals(cached()));
        JsonObject report = MobileProtocol.request();
        report.addProperty("deviceId", shown.device);
        report.addProperty("bindingId", shown.binding);
        report.addProperty("requestId", request);
        report.addProperty("resultToken", resultToken);
        report.add("data", data);
        JsonObject result;
        try {
            result = post("worker/result", bytes(report));
        } catch (Rejected error) {
            if (capability.equals("mcp.sync") && error.status == 400 && error.code.equals("OS_INPUT_INVALID")
                    && data.has("tools") && data.get("tools").isJsonArray()) throw new CatalogRejected();
            throw error;
        }
        require(result.size() == 2 && flag(result, "accepted"));
        if (automatic != null && automatic.live() && shown.equals(cached())) reader.execute(automatic);
    }

    void attachDiagnostics(State shown, String ticket, String report) throws Exception {
        require(shown.linked() && shown.equals(cached()) && ticket.matches("[0-9a-f]{24}"));
        var request = MobileProtocol.request();
        request.addProperty("action", "diagnostics");
        request.addProperty("deviceId", shown.device);
        request.addProperty("bindingId", shown.binding);
        byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest((ticket + "\n" + report).getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder();
        for (byte value : digest) hex.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        request.addProperty("reportDigest", hex.toString());
        var reply = post("challenge", bytes(request));
        expiry(reply);
        String nonce = text(reply, "challenge", SECRET);
        byte[] signed = signer.request(api -> api.worker(nonce, shown.device, shown.binding));
        try {
            var body = parse(new String(signed, StandardCharsets.UTF_8), true);
            body.addProperty("ticketId", ticket);
            body.addProperty("report", report);
            require(shown.equals(cached()));
            var result = post("worker/diagnostics", bytes(body));
            require(flag(result, "accepted") && result.size() == 3);
            text(result, "attachmentId", "[0-9a-f]{24}");
        } finally {
            Arrays.fill(signed, (byte) 0);
        }
    }

    MediaWorker.Review prepareMedia(State shown, Proposal step, String offer, String workerKey) throws Exception {
        require(MEDIA.equals(step.capability) && "offline".equals(step.direction));
        var input = ticket(shown, step);
        input.addProperty("offer", offer);
        input.addProperty("workerKey", workerKey);
        var reply = post("worker/media/prepare", bytes(input));
        require(reply.size() == 3 && shown.equals(cached()));
        var review = new MediaWorker.Review(offer, text(reply, "body", "[a-z0-9.:\\n-]{1,900}"),
                shown.device, shown.binding, workerKey);
        require(review.challenge.equals(text(reply, "challenge", SECRET)));
        return review;
    }

    byte[] issueMedia(State shown, Proposal step, MediaWorker.Lifetime.Request request,
                      MediaWorker.Review review) throws Exception {
        require(MEDIA.equals(step.capability) && "offline".equals(step.direction));
        byte[] proof = mediaProof(request, review);
        try {
            var signed = parse(new String(proof, StandardCharsets.UTF_8), true);
            require(signed.size() == 5 && review.challenge.equals(text(signed, "challenge", SECRET))
                    && shown.device.equals(text(signed, "deviceId", "os-v1:" + UUID))
                    && shown.binding.equals(text(signed, "bindingId", UUID)) && request.active(review));
            var input = ticket(shown, step);
            input.addProperty("signature", text(signed, "signature", "[A-Za-z0-9+/]{512}"));
            var reply = post("worker/media/issue", bytes(input));
            require(reply.size() == 2 && request.active(review) && shown.equals(cached()));
            return java.util.Base64.getDecoder().decode(text(reply, "signature", "[A-Za-z0-9+/]{86}=="));
        } finally { Arrays.fill(proof, (byte) 0); }
    }

    // Not a generic signer: only the locally reconstructed lease challenge, on the active binding.
    byte[] mediaProof(MediaWorker.Lifetime.Request request, MediaWorker.Review review) throws Exception {
        State before = cached();
        require(before != null && before.linked() && before.device().equals(review.grant.device())
                && before.binding().equals(review.grant.binding()) && request.active(review));
        byte[] proof = signer.request(api -> api.worker(review.challenge,before.device(),before.binding()));
        try {
            require(proof != null && request.active(review) && before.equals(cached()));
            return proof;
        } catch (Exception stale) {
            if (proof != null) Arrays.fill(proof,(byte)0);
            throw stale;
        }
    }

    String updateProof(State before, String resource, String inventory) throws Exception {
        require(before != null && before.linked() && before.equals(cached())
                && resource.matches("ota/(feed|[a-f0-9]{64}\\.zip)|apk/(release|[a-f0-9]{64}\\.apk)"));
        var body = MobileProtocol.request();
        body.addProperty("deviceId", before.device);
        body.addProperty("bindingId", before.binding);
        body.addProperty("resource", resource);
        body.addProperty("inventory", inventory);
        var reply = post("updates/challenge", bytes(body));
        require(reply.size() == 3);
        Instant deadline = expiry(reply);
        String nonce = text(reply, "challenge", SECRET);
        byte[] proof = signer.request(api -> api.worker(nonce, before.device, before.binding));
        try {
            require(proof != null && proof.length > 0 && proof.length <= 1536 && before.equals(cached())
                    && Instant.now().isBefore(deadline));
            return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(proof);
        } finally {
            if (proof != null) Arrays.fill(proof, (byte) 0);
        }
    }

    private String challenge(String action, State current) throws IOException {
        JsonObject body = MobileProtocol.request();
        body.addProperty("action", action);
        if (current != null) body.addProperty("deviceId", current.device);
        if ("bind".equals(action) || "worker".equals(action)) body.addProperty("bindingId", current.binding);
        JsonObject reply = post("challenge", bytes(body));
        require(reply.size() == 3);
        expiry(reply);
        return text(reply, "challenge", SECRET);
    }

    private static byte[] bytes(JsonObject json) {
        return json.toString().getBytes(StandardCharsets.UTF_8);
    }

    private JsonObject post(String route, byte[] body) throws IOException {
        require(body != null);
        try {
            int limit = switch (route) {
                case "worker/result" -> 524288;
                case "worker/diagnostics" -> 49152;
                default -> 4096;
            };
            require(body.length > 0 && body.length <= limit);
            DeviceSession.Response response = transport.post(route, body);
            if (response.statusCode() != 200) throw new Rejected(response.statusCode(), response.body());
            return parse(response.body(), true);
        } finally {
            Arrays.fill(body, (byte) 0);
        }
    }

    private static JsonObject parse(String value, boolean versioned) throws IOException {
        require(value != null && value.length() <= 4096);
        try {
            return versioned ? MobileProtocol.versioned(value) : MobileProtocol.parse(value, false);
        } catch (DeviceSession.Failure malformed) {
            throw new IOException();
        }
    }

    private static State state(JsonObject data, String expected, boolean pending) throws IOException {
        require(data.size() == 4);
        String device = text(data, "deviceId", "os-v1:" + UUID);
        require(expected == null || device.equals(expected));
        String binding = JsonNull.INSTANCE.equals(data.get("bindingId")) ? null : text(data, "bindingId", UUID);
        String label = JsonNull.INSTANCE.equals(data.get("accountLabel")) ? null : text(data, "accountLabel", LABEL);
        require(pending ? binding != null && label == null : (binding == null) == (label == null));
        return new State(device, binding, label, pending);
    }

    private static String text(JsonObject data, String key, String pattern) throws IOException {
        require(data.get(key) instanceof JsonPrimitive p && p.isString());
        String value = data.get(key).getAsString();
        require(value.matches(pattern));
        return value;
    }

    private static boolean flag(JsonObject data, String key) throws IOException {
        require(data.get(key) instanceof JsonPrimitive p && p.isBoolean());
        return data.get(key).getAsBoolean();
    }

    private static Instant expiry(JsonObject data) throws IOException {
        try {
            Instant expires = Instant.parse(text(data, "expiresAt", "[0-9T:.Z-]{20,30}"));
            Instant now = Instant.now();
            require(expires.isAfter(now) && !expires.isAfter(now.plusSeconds(240)));
            return expires;
        } catch (DateTimeParseException invalid) {
            throw new IOException();
        }
    }

    private static void require(boolean ok) throws IOException {
        if (!ok) throw new IOException();
    }
}
