package com.f2p.neron.classes.device;

import android.content.Context;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.UUID;

public final class OsChatOrigin {
    private OsChatOrigin() {}

    public static synchronized String diagnosticId(Context context) {
        try {
            OsRegistration.State state = OsPlatform.client(context).cached();
            if (state != null) return state.device();
        } catch (IOException | SecurityException unavailable) {}
        var prefs = context.getSharedPreferences("chat_origin", Context.MODE_PRIVATE);
        String id = prefs.getString("installation", null);
        if (id == null) {
            id = "install-v1:" + UUID.randomUUID();
            prefs.edit().putString("installation", id).apply();
        }
        return id;
    }

    public static String hint(Context context, String messageId) {
        if (context == null) return "unlinked";
        try {
            OsRegistration.State state = OsPlatform.client(context).cached();
            if (state == null || !state.linked()) return "unlinked";
            String input = String.join("\n", "neronos-chat-v1", messageId, state.device(), state.binding());
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (IOException | NoSuchAlgorithmException | SecurityException unavailable) {
            return "unlinked";
        }
    }
}
