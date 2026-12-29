package net.skynes.neronos;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

import net.skynes.neronos.bridge.BridgePolicy;
import net.skynes.neronos.bridge.BridgeV2;
import net.skynes.neronos.bridge.NeronResult;
import net.skynes.neronos.bridge.PhoneVmCapabilities;
import net.skynes.neronos.bridge.RootPolicy;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

final class PhoneRuntime {
    private static final List<String> PROGRAMS = List.of("pwd", "date", "uptime", "uname", "df", "getconf", "id");

    private PhoneRuntime() {}

    interface VmQuery { int read() throws android.os.RemoteException; }

    static JsonObject phoneVm(VmQuery query) {
        var report = new JsonObject();
        report.addProperty("deployable", false);
        report.addProperty("status", "unavailable");
        if (query == null) return report;
        final int bits;
        try {
            bits = query.read();
        } catch (android.os.RemoteException | RuntimeException unavailable) {
            // Older bridges may not implement the transaction. Never reuse a cached grant.
            return report;
        }
        if ((bits & PhoneVmCapabilities.FEATURE) == 0 || (bits & ~31) != 0) {
            report.addProperty("status", "unknown");
            return report;
        }
        report.addProperty("status", "reported");
        report.addProperty("feature", true);
        report.addProperty("protected_vm", (bits & PhoneVmCapabilities.PROTECTED) != 0);
        report.addProperty("non_protected_vm", (bits & PhoneVmCapabilities.NON_PROTECTED) != 0);
        report.addProperty("broker_manage", (bits & PhoneVmCapabilities.MANAGE) != 0);
        report.addProperty("broker_custom", (bits & PhoneVmCapabilities.CUSTOM) != 0);
        report.addProperty("custom_linux_prerequisites", PhoneVmCapabilities.hasCustomLinuxPrerequisites(bits));
        return report;
    }

    static String terminal(Context context, String line) throws Exception {
        return terminal(context, line, new McpJournal.Session());
    }

    static String terminal(Context context, String line, McpJournal.Session trace) throws Exception {
        String[] stages = line.strip().split(" *[|] *", -1);
        if (stages.length > 5) throw new IllegalArgumentException();
        String[] words = stages[0].split(" +");
        if (!PROGRAMS.contains(words[0]) || words.length > 2) throw new IllegalArgumentException();
        for (int index = 1; index < stages.length; index++) {
            if (!ExecSessions.FILTERS.contains(stages[index])) throw new IllegalArgumentException();
        }
        var input = new JsonObject();
        input.addProperty("runtime", "android");
        input.addProperty("program", words[0]);
        var args = new JsonArray();
        if (words.length == 2) args.add(words[1]);
        input.add("args", args);
        input.addProperty("cwd_ref", "workspace");
        input.addProperty("timeout_ms", 3000);
        if (!PhoneToolRegistry.accepts("nos_exec", input, true)) throw new IllegalArgumentException();
        var data = new JsonObject();
        try (var log = new McpJournal(context, McpJournal.Source.AGENT_CHAT, "nos_exec", null, trace)) {
            execute(context, input, data);
            log.status(data.get("timed_out").getAsBoolean() ? "timeout" : data.get("exit_code").getAsInt() == 0 ? "done" : "failed");
        }
        if (data.get("timed_out").getAsBoolean()) return "Время выполнения истекло.";
        if (data.get("exit_code").getAsInt() != 0) return "Ошибка команды: " + data.get("stderr").getAsString();
        String value = data.get("stdout").getAsString().stripTrailing();
        for (int index = 1; index < stages.length; index++) value = ExecSessions.filter(stages[index], value);
        return value.substring(0, Math.min(4096, value.length()));
    }

    private static void requestStore(Context context, java.util.function.Consumer<android.app.PendingIntent> approval,
                                     AppSearch.Item item, String id) throws IOException {
        if (approval == null) throw new IOException("Foreground approval required");
        var intent = new android.content.Intent(context, StoreActivity.class).setAction(id)
                .putExtra("candidate_ref", StoreOperations.remember(item)).putExtra("request_id", id)
                .putExtra("target", item.subject());
        StoreOperations.update(context, id, item.subject(), "pending_confirmation");
        approval.accept(android.app.PendingIntent.getActivity(context, 0, intent,
                android.app.PendingIntent.FLAG_ONE_SHOT | android.app.PendingIntent.FLAG_IMMUTABLE));
    }

    static JsonObject run(Context context, LocalToolCallParser.Parsed call,
                          java.util.function.Consumer<android.app.PendingIntent> approval) {
        return run(context, call, approval, new McpJournal.Session());
    }

    static JsonObject run(Context context, LocalToolCallParser.Parsed call,
                          java.util.function.Consumer<android.app.PendingIntent> approval, McpJournal.Session trace) {
        var source = approval == null ? McpJournal.Source.LOCAL_CHAT : McpJournal.Source.LOCAL_VOICE;
        try (var log = new McpJournal(context, source, PhoneToolRegistry.known(call.text()) ? call.text() : "unknown", null, trace)) {
            return log.result(execute(context, call, approval));
        }
    }

    private static JsonObject execute(Context context, LocalToolCallParser.Parsed call,
                                      java.util.function.Consumer<android.app.PendingIntent> approval) {
        boolean voice = approval != null;
        JsonObject result = new JsonObject();
        JsonObject data = new JsonObject();
        JsonObject args = call.arguments();
        if (call.kind() != LocalToolCallParser.Kind.TOOL || !PhoneToolRegistry.accepts(call.text(), args, voice)) {
            result.addProperty("status", "blocked");
            return result;
        }
        try {
            var service = SystemLink.INSTANCE.operations();
            switch (call.text()) {
                case "nos_vpn_status" -> data = com.f2p.neron.classes.device.NeronVpnService.status();
                case "nos_power_gestures_get", "nos_power_gestures_set" -> {
                    return PowerGestureTools.call(context, call.text(), args, approval);
                }
                case "nos_hotspot_status", "nos_hotspot_set", "nos_hotspot_password_change", "nos_hotspot_rename", "nos_hotspot_band_set" -> {
                    return HotspotTools.call(context, call.text(), args, approval);
                }
                case "nos_device_battery_health" -> data = PhoneHealth.batteryHealth(context);
                case "nos_device_battery_usage" -> data = BatteryReport.read(args);
                case "nos_diagnose" -> data = PhoneHealth.diagnose(context, args.get("scope").getAsString());
                case "nos_repair" -> {
                    String id = "repair-" + UUID.randomUUID();
                    var intent = new android.content.Intent(context, RepairActivity.class).setAction(id)
                            .putExtra("issued", android.os.SystemClock.elapsedRealtime());
                    approval.accept(android.app.PendingIntent.getActivity(context, 0, intent,
                            android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_ONE_SHOT));
                    result.addProperty("request_id", id);
                    result.addProperty("status", "pending_confirmation");
                    return result;
                }
                case "nos_exec_session", "nos_exec_status", "nos_exec_write", "nos_exec_read", "nos_exec_list", "nos_exec_stop" -> {
                    data = ExecSessions.call(context, call.text(), args);
                    if (data == null) {
                        result.addProperty("status", "blocked");
                        return result;
                    }
                }
                case "nos_phone_capabilities" -> {
                    data.add("tools", PhoneToolRegistry.catalog(voice, PowerGestureTools.available(context)));
                    data.add("phone_vm", phoneVm(service == null ? null : service::getPhoneVmCapabilities));
                }
                case "nos_app_info" -> data = AppOperations.info(context, args.get("package").getAsString());
                case "nos_app_start" -> data = AppOperations.start(context, args.get("package").getAsString());
                case "nos_app_stop" -> data = AppOperations.stop(context, args.get("package").getAsString());
                case "nos_store_list" -> data.add("stores", StoreCatalog.list());
                case "nos_store_install", "nos_sotre_install" -> {
                    String storeId = args.get("store").getAsString();
                    String requestId = UUID.randomUUID().toString();
                    StoreCatalog.Entry store = StoreCatalog.get(storeId);
                    if (store == null || !store.installable()) throw new IOException();
                    boolean settings = AgentInstaller.needsSourcePermission(context);
                    var item = new AppSearch.Item("official", store.name(), store.packageName(), AppSearch.Route.APK,
                            "rustore_instruction".equals(store.resolver()) ? null : store.apkUrl());
                    String phase;
                    if (settings) {
                        requestStore(context, approval, item, requestId);
                        phase = "pending_confirmation";
                    } else if (ApkInstallJob.enqueue(context, item, requestId)) {
                        phase = "downloading";
                    } else {
                        StoreInstaller.submit(context, storeId, requestId);
                        phase = "submitted";
                    }
                    data.addProperty("request_id", requestId);
                    data.addProperty("store", store.id());
                    data.addProperty("name", store.name());
                    data.addProperty("package", store.packageName());
                    data.addProperty("source_url", store.sourceUrl());
                    data.addProperty("phase", phase);
                    result.addProperty("status", phase);
                    result.add("data", data);
                    return result;
                }
                case "nos_store_sources" -> {
                    var sources = new JsonArray();
                    AppSearch.SOURCES.forEach(sources::add);
                    data.add("sources", sources);
                }
                case "nos_store_search" -> data = StoreOperations.search(new AppSearch.Query(
                        args.get("query").getAsString(), args.get("source").getAsString(), false));
                case "nos_store_app_install", "nos_store_status" -> {
                    String id;
                    if (call.text().equals("nos_store_app_install")) {
                        if (!(context instanceof android.app.Activity activity) || !activity.hasWindowFocus()) throw new IOException();
                        var item = StoreOperations.take(args.get("candidate_ref").getAsString());
                        id = UUID.randomUUID().toString();
                        if (item.source().equals("appgallery") && item.packageName() == null) {
                            item = new AppSearch.Item("appgallery", item.title(), null, AppSearch.Route.GALLERY_SEARCH, item.title());
                        }
                        if (AgentInstaller.needsSourcePermission(context) || item.requiredStore() != null && !AgentInstaller.automatic()
                                && context.getPackageManager().getLaunchIntentForPackage(item.requiredStore()) == null) {
                            requestStore(context, approval, item, id);
                        } else if (!ApkInstallJob.enqueue(context, item, id)) {
                            StoreOperations.install(activity, item, id, () -> !activity.isFinishing() && activity.hasWindowFocus());
                        }
                    } else id = args.get("request_id").getAsString();
                    data = StoreOperations.status(context, id);
                    String state = data.get("state").getAsString();
                    result.addProperty("status", state.equals("installed") ? "done" : state);
                    result.add("data", data);
                    return result;
                }
                case "nos_device_info" -> {
                    data.addProperty("model", Build.MODEL);
                    data.addProperty("release", Build.VERSION.RELEASE);
                    data.addProperty("sdk", Build.VERSION.SDK_INT);
                    data.addProperty("build", Build.ID);
                }
                case "nos_device_name" -> {
                    String name = Settings.Global.getString(context.getContentResolver(), Settings.Global.DEVICE_NAME);
                    if (name == null || name.isBlank()) throw new IOException();
                    data.addProperty("name", name);
                }
                case "nos_aod_get" -> data = com.google.gson.JsonParser.parseString(service.readAmbient()).getAsJsonObject();
                case "nos_device_rename", "nos_lock_shortcut", "nos_aod_set", "nos_aod_layout", "nos_aod_profile", "nos_aod_schedule" -> {
                    boolean rename = call.text().equals("nos_device_rename");
                    String id = (rename ? "rename-" : "ambient-") + UUID.randomUUID();
                    NeronResult response = rename ? service.requestRename(id, args.get("name").getAsString())
                            : service.requestAmbient(id, switch (call.text()) {
                                case "nos_lock_shortcut" -> args.get("slot").getAsString() + "=" + args.get("item").getAsString();
                                case "nos_aod_set" -> args.get("setting").getAsString() + "=" + args.get("value").getAsString();
                                case "nos_aod_layout" -> args.get("profile").getAsString() + "=" + args.get("rows").getAsString();
                                case "nos_aod_schedule" -> "night_hours=" + args.get("hours").getAsString();
                                default -> "profile=" + args.get("profile").getAsString();
                            });
                    if (!id.equals(response.requestId()) || response.operation() != (rename ? BridgeV2.OP_RENAME : BridgeV2.OP_AMBIENT)
                            || service != SystemLink.INSTANCE.operations()) throw new IOException();
                    if (response.status() == BridgeV2.PENDING_CONFIRMATION && (response.confirmation() == null
                            || !BridgePolicy.SYSTEM.equals(response.confirmation().getCreatorPackage()))) throw new IOException();
                    result.addProperty("status", phase(response));
                    if (response.status() == BridgeV2.PENDING_CONFIRMATION) {
                        result.addProperty("request_id", id);
                        approval.accept(response.confirmation());
                    }
                    return result;
                }
                case "nos_action_status", "nos_action_cancel" -> {
                    String id = args.get("request_id").getAsString();
                    NeronResult response = call.text().equals("nos_action_cancel") ? service.cancelOperation(id) : service.getOperation(id);
                    if (!id.equals(response.requestId()) || response.operation() == 0) throw new IOException();
                    data.addProperty("request_id", id);
                    data.addProperty("phase", phase(response));
                }
                case "nos_settings_read" -> {
                    JsonObject values = new JsonObject();
                    int flags = service == null ? 0 : service.getStatusFlags();
                    for (var key : args.getAsJsonArray("keys")) {
                        String field = key.getAsString();
                        values.add(field, JsonNull.INSTANCE);
                        switch (field) {
                            case "wifi" -> flag(values, field, flags, BridgePolicy.HAS_WIFI, BridgePolicy.WIFI_ON);
                            case "bluetooth" -> flag(values, field, flags, BridgePolicy.HAS_BLUETOOTH, BridgePolicy.BLUETOOTH_ON);
                            case "dnd" -> flag(values, field, flags, BridgePolicy.HAS_DND, BridgePolicy.DND_ON);
                            case "rotation" -> flag(values, field, flags, BridgePolicy.HAS_ROTATION, BridgePolicy.ROTATION_ON);
                            case "power_save" -> flag(values, field, flags, BridgePolicy.HAS_POWER_SAVE, BridgePolicy.POWER_SAVE_ON);
                            case "brightness", "screen_timeout_ms" -> {
                                String setting = field.equals("brightness") ? Settings.System.SCREEN_BRIGHTNESS : Settings.System.SCREEN_OFF_TIMEOUT;
                                int value = Settings.System.getInt(context.getContentResolver(), setting, -1);
                                if (value >= 0) values.addProperty(field, value);
                            }
                        }
                    }
                    data.add("values", values);
                    data.addProperty("timestamp_ms", System.currentTimeMillis());
                }
                case "nos_worker_status" -> {
                    var peer = com.f2p.neron.classes.netbird.NetBirdWorkerController.getDefault(context.getApplicationContext()).status();
                    data.addProperty("netbird_available", peer.isAvailable());
                    data.addProperty("netbird_connected", peer.isConnected());
                    data.addProperty("system_service", service != null && service.asBinder().isBinderAlive());
                    data.addProperty("remote_access", com.f2p.neron.classes.device.RemoteAccess.enabled(context));
                    data.addProperty("connected", false);
                }
                case "nos_exec_programs" -> {
                    JsonArray programs = new JsonArray();
                    for (String name : PROGRAMS) if (new File("/system/bin", name).canExecute()) programs.add(name);
                    if (voice && service != null) {
                        try {
                            for (String name : RootPolicy.PROGRAMS) {
                                if (service.rootAvailable(name)) programs.add(name);
                            }
                        } catch (android.os.RemoteException | SecurityException unavailable) {
                            android.util.Log.d("NeronRoot", "No diagnostic bridge");
                        }
                    }
                    data.add("programs", programs);
                    data.add("args", new JsonArray());
                }
                case "nos_exec" -> {
                    String program = args.get("program").getAsString();
                    if (RootPolicy.opcode(program) == 0) {
                        execute(context, args, data);
                        break;
                    }
                    if (!voice || service == null || !service.rootAvailable(program)) {
                        result.addProperty("status", "blocked");
                        return result;
                    }
                    String id = "exec-" + UUID.randomUUID();
                    var response = service.requestRootDiagnostic(id, program, args.get("timeout_ms").getAsInt());
                    if (service != SystemLink.INSTANCE.operations() || !id.equals(response.requestId())
                            || response.operation() != BridgeV2.OP_ROOT_DIAGNOSTIC) throw new IOException();
                    if (response.status() != BridgeV2.DONE) {
                        if (response.status() == BridgeV2.PENDING_CONFIRMATION) {
                            var prompt = response.confirmation();
                            if (prompt == null || !BridgePolicy.SYSTEM.equals(prompt.getCreatorPackage())) throw new IOException();
                            approval.accept(prompt);
                        }
                        result.addProperty("status", phase(response));
                        result.addProperty("request_id", id);
                        return result;
                    }
                    data.addProperty("request_id", id);
                    data.addProperty("exit_code", 0);
                    data.addProperty("stdout", RootPolicy.output(program));
                    data.addProperty("stderr", "");
                    data.addProperty("timed_out", false);
                    data.addProperty("truncated", false);
                }
                default -> throw new IOException();
            }
            result.addProperty("status", "done");
            result.add("data", data);
        } catch (Exception unavailable) {
            if (unavailable instanceof InterruptedException) Thread.currentThread().interrupt();
            result.addProperty("status", "unknown");
        }
        return result;
    }

    private static void flag(JsonObject values, String key, int flags, int available, int enabled) {
        if ((flags & available) != 0) values.addProperty(key, (flags & enabled) != 0);
    }

    private static String phase(NeronResult result) {
        return switch (result.status()) {
            case BridgeV2.PENDING_CONFIRMATION -> "pending_confirmation";
            case BridgeV2.CANCELLED -> "cancelled";
            case BridgeV2.DONE -> "done";
            case BridgeV2.DENIED -> "denied";
            case BridgeV2.EXPIRED -> "expired";
            case BridgeV2.FAILED -> "failed";
            default -> "unknown";
        };
    }

    private static void execute(Context context, JsonObject args, JsonObject data) throws Exception {
        String program = args.get("program").getAsString();
        if (!PROGRAMS.contains(program)) throw new IOException();
        File directory = new File(context.getNoBackupFilesDir(), "workspace");
        if (!directory.mkdirs() && !directory.isDirectory()) throw new IOException();
        var command = new java.util.ArrayList<String>();
        command.add("/system/bin/" + program);
        for (var argument : args.getAsJsonArray("args")) command.add(argument.getAsString());
        if (program.equals("df")) command.add("/data");
        ProcessBuilder builder = new ProcessBuilder(command).directory(directory);
        builder.environment().clear();
        Process process = builder.start();
        try (InputStream output = process.getInputStream(); InputStream errors = process.getErrorStream()) {
            process.getOutputStream().close();
            boolean finished = process.waitFor(args.get("timeout_ms").getAsInt(), TimeUnit.MILLISECONDS);
            if (!finished) process.destroyForcibly();
            data.addProperty("request_id", "exec-" + UUID.randomUUID());
            data.addProperty("timed_out", !finished);
            data.addProperty("exit_code", finished ? process.exitValue() : null);
            byte[] stdout = finished ? output.readNBytes(4097) : new byte[0];
            byte[] stderr = finished ? errors.readNBytes(4097) : new byte[0];
            data.addProperty("stdout", new String(stdout, 0, Math.min(stdout.length, 4096), StandardCharsets.UTF_8));
            data.addProperty("stderr", new String(stderr, 0, Math.min(stderr.length, 4096), StandardCharsets.UTF_8));
            data.addProperty("truncated", !finished || stdout.length > 4096 || stderr.length > 4096);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
