package com.f2p.neron.classes.device;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Set;
import java.util.function.BooleanSupplier;

final class StudioTools {
    static final String PACKAGE = "net.skynes.studio";
    private static final String AUTHORITY = PACKAGE + ".projects";
    private static final String PERMISSION = PACKAGE + ".PROJECT";

    static boolean available(Context app) {
        var pm = app.getPackageManager();
        var provider = pm.resolveContentProvider(AUTHORITY, 0);
        return provider != null && PACKAGE.equals(provider.packageName) && provider.exported
                && PERMISSION.equals(provider.readPermission) && PERMISSION.equals(provider.writePermission)
                && app.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
                && pm.checkSignatures(PACKAGE, app.getPackageName()) == PackageManager.SIGNATURE_MATCH;
    }

    static boolean valid(String name, JsonObject args) {
        var required = switch (name) {
            case "nos_studio_status", "nos_studio_stop" -> Set.<String>of();
            case "nos_studio_read", "nos_studio_build", "nos_studio_show" -> Set.of("version");
            case "nos_studio_slice" -> Set.of("version", "offset");
            case "nos_studio_patch" -> Set.of("version", "offset", "remove", "insert");
            case "nos_studio_apply" -> Set.of("version", "html");
            case "nos_studio_test" -> Set.of("version", "click", "expected");
            default -> null;
        };
        if (required == null || !args.keySet().equals(required)) return false;
        for (String key : required) {
            var field = args.get(key);
            if (key.equals("offset") || key.equals("remove")) {
                if (!field.isJsonPrimitive() || !field.getAsJsonPrimitive().isNumber()
                        || !field.getAsString().matches("0|[1-9][0-9]{0,4}") || field.getAsInt() > 16384) return false;
                continue;
            }
            if (!field.isJsonPrimitive() || !field.getAsJsonPrimitive().isString()) return false;
            String value = field.getAsString();
            if (value.indexOf(0) >= 0 || !switch (key) {
                case "version" -> value.matches("[a-f0-9]{16}:[1-9][0-9]{0,9}");
                case "html" -> !value.isBlank() && value.length() <= 16384 && StandardCharsets.UTF_8.newEncoder().canEncode(value);
                case "insert" -> value.length() <= 384 && StandardCharsets.UTF_8.newEncoder().canEncode(value)
                        && value.chars().noneMatch(symbol -> symbol < 32 && symbol != 9 && symbol != 10 && symbol != 13);
                case "click" -> value.matches("[a-zA-Z0-9_.:-]{0,64}");
                case "expected" -> value.length() <= 160;
                default -> false;
            }) return false;
        }
        return true;
    }

    private static boolean boundary(String source, int index) {
        return index >= 0 && index <= source.length() && (index == source.length() || !Character.isLowSurrogate(source.charAt(index)));
    }

    static JsonObject fragment(JsonObject args, String source) {
        var result = new JsonObject();
        result.addProperty("status", "invalid_range");
        int start = args.get("offset").getAsInt();
        if (!boundary(source, start)) return result;
        if (args.has("insert")) {
            int end = start + args.get("remove").getAsInt();
            if (!boundary(source, end)) return result;
            String replacement = source.substring(0, start) + args.get("insert").getAsString() + source.substring(end);
            if (replacement.isBlank() || replacement.length() > 16384) return result;
            result.addProperty("html", replacement);
        } else {
            int end = Math.min(source.length(), start + 1024);
            if (!boundary(source, end)) end--;
            result.addProperty("html", source.substring(start, end));
            result.addProperty("next", end);
            result.addProperty("length", source.length());
        }
        result.addProperty("status", "ok");
        result.add("version", args.get("version"));
        return result;
    }

    private static JsonObject send(android.content.ContentProviderClient client, String action, String session, JsonObject args) throws Exception {
        var extras = new Bundle();
        extras.putString("payload", args.toString());
        var result = client.call(action, session, extras);
        if (result == null || !result.containsKey("result")) throw new IllegalStateException();
        return JsonParser.parseString(result.getString("result")).getAsJsonObject();
    }

    static JsonObject call(Context app, String scope, String name, JsonObject args, BooleanSupplier active) {
        var error = new JsonObject();
        error.addProperty("status", "blocked");
        var lock = app.getSystemService(KeyguardManager.class);
        String grant = RemoteAccess.fullGrant(app);
        if (grant == null || !valid(name, args) || !scope.matches("[a-f0-9]{64}") || !available(app)
                || lock == null || lock.isKeyguardLocked() || !active.getAsBoolean()) return error;
        try (var client = app.getContentResolver().acquireUnstableContentProviderClient(AUTHORITY)) {
            if (client == null) return error;
            String session = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                    (scope + ":" + grant).getBytes(StandardCharsets.UTF_8)));
            String action = name.substring("nos_studio_".length());
            boolean fragment = action.equals("slice") || action.equals("patch");
            var result = send(client, fragment ? "read" : action, session, args);
            if (!active.getAsBoolean() || lock.isKeyguardLocked() || !grant.equals(RemoteAccess.fullGrant(app))) return error;
            if (!fragment || !"ok".equals(result.get("status").getAsString())) return result;
            var part = fragment(args, result.get("html").getAsString());
            if (action.equals("slice") || !part.has("html")) return part;
            part.remove("status");
            var saved = send(client, "apply", session, part);
            if (!active.getAsBoolean() || lock.isKeyguardLocked() || !grant.equals(RemoteAccess.fullGrant(app))) return error;
            return saved;
        } catch (Exception unavailable) { }
        error.addProperty("status", "unknown");
        return error;
    }
}
