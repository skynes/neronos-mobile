package net.skynes.neronos;

import com.f2p.neron.App;
import com.f2p.neron.classes.device.OsChatOrigin;

import java.util.Locale;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

final class PhoneTrace {
    enum Source { NAV_BAR, SIDE_BUTTON, HOME, CHAT }

    private final Source source;
    private final String interaction = UUID.randomUUID().toString();
    private final Supplier<String> identity;
    private String device;

    PhoneTrace(Source source) {
        this(source, () -> OsChatOrigin.diagnosticId(App.getApplication()));
    }

    PhoneTrace(Source source, Supplier<String> identity) {
        this.source = source;
        this.identity = identity;
    }

    synchronized void headers(String operation, BiConsumer<String, String> set) {
        if (device == null) device = identity.get();
        set.accept("X-Neron-Device-Id", device);
        set.accept("X-Neron-Device-Type", "phone");
        set.accept("X-Neron-Source", source.name().toLowerCase(Locale.ROOT));
        set.accept("X-Neron-Operation", operation);
        set.accept("X-Neron-Interaction-Id", interaction);
        set.accept("X-Request-Id", UUID.randomUUID().toString());
    }

    okhttp3.Request tag(okhttp3.Request request, String operation) {
        if (!request.url().isHttps() || !("https://" + request.url().host()).equals(NeronAccountChat.ORIGIN) || request.url().port() != 443) {
            throw new SecurityException();
        }
        var builder = request.newBuilder();
        headers(operation, builder::header);
        return builder.build();
    }
}
