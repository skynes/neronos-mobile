package net.skynes.neronos;

import android.content.Context;
import android.text.format.Formatter;

import com.f2p.neron.R;
import com.f2p.neron.classes.agent.NeronAgentCore;

import org.json.JSONException;
import org.json.JSONObject;

import java.text.DateFormat;
import java.util.Date;
import java.util.UUID;

import static net.skynes.neronos.TaskJournal.Outcome;

/** No user strings, arbitrary tool names or URIs enter the shared broker. */
final class LocalTools {
    private LocalTools() {}
    record Reply(Outcome outcome, String text, String torchCamera) {
        Reply(Outcome outcome, String text) { this(outcome, text, null); }
    }

    static Reply executeTool(Context context, UUID id, LocalCommand command, McpJournal.Source source, McpJournal.Session trace) {
        try (var log = new McpJournal(context, source, PhoneToolRegistry.name(command), null, trace)) {
            var reply = execute(context, id, command);
            log.status(switch (reply.outcome()) {
                case DONE -> "done";
                case REQUESTED -> "submitted";
                case DENIED -> "denied";
                case REJECTED -> "blocked";
                default -> "failed";
            });
            return reply;
        }
    }

    static Reply execute(Context context, UUID id, LocalCommand command) {
        try {
            JSONObject args = new JSONObject();
            String tool;
            switch (command) {
                case TIME -> {
                    String time = android.text.format.DateFormat.getTimeFormat(context).format(new Date());
                    return new Reply(Outcome.DONE, context.getString(R.string.local_time_result, time));
                }
                case DATE -> {
                    var locale = context.getResources().getConfiguration().getLocales().get(0);
                    String day = DateFormat.getDateInstance(DateFormat.FULL, locale).format(new Date());
                    return new Reply(Outcome.DONE, context.getString(R.string.local_date_result, day));
                }
                case BATTERY -> tool = "device.battery";
                case STORAGE -> tool = "device.storage";
                case LIGHT_ON, LIGHT_OFF -> {
                    tool = "torch.set";
                    args.put("enabled", command == LocalCommand.LIGHT_ON);
                }
                default -> { return new Reply(Outcome.REJECTED, context.getString(R.string.local_unknown)); }
            }
            JSONObject call = new JSONObject().put("tool", tool)
                    .put("arguments", args).put("call_id", id.toString());
            JSONObject result = new NeronAgentCore(context).executeToolCall(call);
            if (!id.toString().equals(result.optString("call_id"))
                    || !tool.equals(result.optString("capability"))) return failed(context);
            if (!result.optBoolean("ok")) {
                JSONObject error = result.optJSONObject("error");
                String code = error == null ? "" : error.optString("code");
                return switch (code) {
                    case "camera_busy" -> new Reply(Outcome.ERROR, context.getString(R.string.local_camera_busy));
                    case "camera_permission_required" -> new Reply(Outcome.DENIED, context.getString(R.string.local_camera_denied));
                    case "torch_unavailable" -> new Reply(Outcome.ERROR, context.getString(R.string.local_no_flash));
                    default -> failed(context);
                };
            }
            JSONObject data = result.getJSONObject("data");
            if (command == LocalCommand.STORAGE) {
                long bytes = data.optLong("available_bytes", -1);
                if (bytes < 0 || bytes > data.optLong("total_bytes", -1)) return failed(context);
                return new Reply(Outcome.DONE, context.getString(R.string.local_storage_result,
                        Formatter.formatFileSize(context, bytes)));
            }
            if (command == LocalCommand.BATTERY) {
                int level = data.optInt("level_percent", -1);
                if (level < 0 || level > 100 || !data.optBoolean("present", true)) return failed(context);
                return new Reply(Outcome.DONE, context.getString(data.optBoolean("charging")
                        ? R.string.local_charging : R.string.local_battery_result, level));
            }
            if (data.getBoolean("enabled") != (command == LocalCommand.LIGHT_ON)) return failed(context);
            return new Reply(Outcome.REQUESTED, context.getString(command == LocalCommand.LIGHT_ON
                    ? R.string.local_on_requested : R.string.local_off_requested), data.getString("camera_id"));
        } catch (JSONException | RuntimeException unavailable) {
            return failed(context);
        }
    }

    private static Reply failed(Context context) {
        return new Reply(Outcome.ERROR, context.getString(R.string.local_failure));
    }
}
