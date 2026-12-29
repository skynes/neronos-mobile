package net.skynes.neronos.lanmcp;

import android.content.Context;
import com.f2p.neron.BuildConfig;
import com.f2p.neron.classes.device.LanGateway;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

final class PhoneRpc {
    private final LanGateway gateway;
    private boolean initialized;
    private boolean ready;
    java.util.function.Consumer<JSONObject> onReturn;

    PhoneRpc(Context context, String scope, BooleanSupplier active) {
        gateway = new LanGateway(context, scope, active);
    }

    private JSONObject error(JSONObject reply, int code, String message) throws Exception {
        return reply.put("error", new JSONObject().put("code", code).put("message", message));
    }

    JSONObject handle(String line) throws Exception {
        var reply = new JSONObject().put("jsonrpc", "2.0").put("id", JSONObject.NULL);
        JSONObject request;
        try { request = new JSONObject(line); }
        catch (org.json.JSONException invalid) { return error(reply, -32700, "Parse error"); }
        String method = request.optString("method");
        if (!"2.0".equals(request.opt("jsonrpc")) || method.isEmpty()) return error(reply, -32600, "Invalid request");
        if (!request.has("id")) {
            if (onReturn != null && method.equals("notifications/neron/return") && request.optJSONObject("params") != null) {
                onReturn.accept(request.getJSONObject("params"));
                onReturn = null;
            }
            if (initialized && method.equals("notifications/initialized")) ready = true;
            return null;
        }
        Object id = request.get("id");
        if (!(id instanceof String || id instanceof Integer || id instanceof Long)) return error(reply, -32600, "Invalid id");
        reply.put("id", id);
        var params = request.optJSONObject("params");
        if (method.equals("ping")) return reply.put("result", new JSONObject());
        if (method.equals("initialize") && !initialized) {
            if (params == null || params.optJSONObject("clientInfo") == null || params.optJSONObject("capabilities") == null
                    || !(params.opt("protocolVersion") instanceof String)) return error(reply, -32602, "Invalid parameters");
            String version = params.getString("protocolVersion");
            if (!Set.of("2025-11-25", "2025-06-18", "2025-03-26").contains(version)) version = "2025-11-25";
            initialized = true;
            return reply.put("result", new JSONObject().put("protocolVersion", version)
                    .put("capabilities", new JSONObject().put("tools", new JSONObject()))
                    .put("serverInfo", new JSONObject().put("name", "neronos-lan").put("version", BuildConfig.VERSION_NAME)));
        }
        if (!ready) return error(reply, -32002, "Not initialized");
        try {
            if (method.equals("tools/list")) return reply.put("result", new JSONObject().put("tools", gateway.tools()));
            if (!method.equals("tools/call")) return error(reply, -32601, "Method not found");
            if (params == null || !(params.opt("name") instanceof String)
                    || params.has("arguments") && params.optJSONObject("arguments") == null
                    || params.has("scope") || params.has("background")) return error(reply, -32602, "Invalid parameters");
            var result = gateway.call(params.getString("name"), params.optJSONObject("arguments"));
            if (result == null) return error(reply, -32602, "Unknown tool or invalid arguments");
            var content = new JSONArray();
            Object preview = "nos_hands_ocr".equals(params.getString("name")) ? result.remove("visionJpeg") : null;
            content.put(new JSONObject().put("type", "text").put("text", result.toString()));
            if (preview instanceof String jpeg) content.put(new JSONObject().put("type", "image").put("mimeType", "image/jpeg").put("data", jpeg));
            return reply.put("result", new JSONObject().put("content", content).put("structuredContent", result));
        } catch (Exception unavailable) {
            return error(reply, -32603, "Tool unavailable");
        }
    }
}
