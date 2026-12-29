package com.f2p.neron.classes.device;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.io.IOException;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;

/** A short-lived session kept only by the visible conversation. No cookies or WebView credentials. */
public final class CloudAccess {
    public enum Error { ACCOUNT, CODE, ACCESS, LIMIT, NETWORK, PENDING, SOURCES, INTERRUPTED, REJECTED, INVALID }

    public static final class Failure extends Exception {
        public final Error reason;
        private Failure(Error reason) { super(reason.name()); this.reason = reason; }
    }

    private final DeviceSession device;
    private final Supplier<DeviceSession.Transport> transports;
    private final String token, binding;
    private final Instant expires;

    public static CloudAccess connect(DeviceSession device, String code) throws Failure {
        return connect(device, code, DeviceHttps::new);
    }

    static CloudAccess connect(DeviceSession device, String input, Supplier<DeviceSession.Transport> transports)
            throws Failure {
        String code = input.trim().toUpperCase(Locale.ROOT);
        if (!code.matches("[A-Z2-9]{12}")) throw new Failure(Error.CODE);
        try {
            JsonObject reply = device.exchangeAiCode(code);
            if (reply.size() != 4 || !(reply.get("aiToken") instanceof JsonPrimitive p) || !p.isString()
                    || !p.getAsString().matches("neron-ai-v1[.][A-Za-z0-9_-]{43}")) throw new Failure(Error.INVALID);
            Instant until = Instant.parse(reply.get("expiresAt").getAsString());
            if (!until.isAfter(Instant.now())) throw new Failure(Error.ACCESS);
            return new CloudAccess(device, transports, p.getAsString(), reply.get("bindingId").getAsString(), until);
        } catch (DeviceSession.Failure error) {
            throw new Failure(switch (error.code()) {
                case DeviceSession.NETWORK -> Error.NETWORK;
                case DeviceSession.INVALID_RESPONSE -> Error.CODE;
                default -> Error.ACCOUNT;
            });
        } catch (RuntimeException malformed) {
            throw new Failure(Error.INVALID);
        }
    }

    private CloudAccess(DeviceSession device, Supplier<DeviceSession.Transport> transports,
                        String token, String binding, Instant expires) {
        this.device = device;
        this.transports = transports;
        this.token = token;
        this.binding = binding;
        this.expires = expires;
    }

    public Instant expiresAt() { return expires; }
    public Call newCall() { return new Call(); }

    private void check() throws Failure {
        try {
            if (!expires.isAfter(Instant.now()) || !binding.equals(device.status().bindingId())) {
                throw new Failure(Error.ACCESS);
            }
        } catch (DeviceSession.Failure lost) {
            throw new Failure(Error.ACCOUNT);
        }
    }

    public final class Call {
        private final DeviceSession.Transport transport = transports.get();
        private volatile boolean cancelled;

        public void cancel() {
            cancelled = true;
            transport.cancel();
        }

        public JsonObject execute(String route, JsonObject body) throws Failure {
            if (!Set.of("chat", "search", "vision").contains(route)) throw new Failure(Error.INVALID);
            check();
            if (cancelled || Thread.currentThread().isInterrupted()) throw new Failure(Error.NETWORK);
            try {
                var response = transport.post("ai/" + route, token, body.toString());
                check();
                if (cancelled) throw new Failure(Error.NETWORK);
                switch (response.statusCode()) {
                    case 401, 403 -> throw new Failure(Error.ACCESS);
                    case 402, 429 -> throw new Failure(Error.LIMIT);
                    case 408, 504 -> throw new Failure(Error.NETWORK);
                }
                JsonObject data = MobileProtocol.parse(response.body(), true);
                if (response.statusCode() == 200) return data;
                if (new JsonPrimitive("MOBILE_AI_INTERRUPTED").equals(data.get("code"))
                        || new JsonPrimitive("MOBILE_AI_UNAVAILABLE").equals(data.get("code"))) {
                    throw new Failure(Error.INTERRUPTED);
                }
                if (new JsonPrimitive("MOBILE_SOURCES_MISSING").equals(data.get("code"))) throw new Failure(Error.SOURCES);
                if (new JsonPrimitive("MOBILE_REQUEST_PENDING").equals(data.get("code"))) throw new Failure(Error.PENDING);
                throw new Failure(Error.REJECTED);
            } catch (DeviceSession.Failure invalid) {
                throw new Failure(Error.INVALID);
            } catch (IOException | RuntimeException error) {
                throw new Failure(Error.NETWORK);
            }
        }
    }
}
