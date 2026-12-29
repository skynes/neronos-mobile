package net.skynes.neronos;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.util.Log;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.f2p.neron.R;
import com.f2p.neron.BuildConfig;
import com.f2p.neron.classes.device.VpnBoxSource;

import net.skynes.neronos.AgentChat.Action;
import net.skynes.neronos.localai.LocalAiRuntime;
import net.skynes.neronos.localai.LocalModelCatalog;
import net.skynes.neronos.localai.LocalModelPreferences;
import net.skynes.neronos.localai.LocalModelSpec;
import net.skynes.neronos.localai.LocalModelStore;
import net.skynes.neronos.localai.LocalResourceGuard;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class AgentChatActivity extends AppCompatActivity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final List<LocalModelSpec> models = LocalModelCatalog.all();
    private Spinner target;
    private EditText input;
    private NeronAccountChat account;
    private TextView notice, status;
    private ChatPalette palette;
    private Button send;
    private LinearLayout messages;
    private ScrollView scroll;
    private String session;
    private final ArrayList<DragonThread.Turn> turns = new ArrayList<>();
    private LocalModelSpec previousModel;
    private McpJournal.Session toolSession;
    private int selected = -1, generation;
    private Future<?> job;
    private AgentChat.CloudCall call;
    private AlertDialog confirmation;
    private Action torch;
    private final androidx.activity.result.ActivityResultLauncher<Intent> stores = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), response -> {
                Intent data = response.getData();
                if (data != null && data.hasExtra("summary")) phone(data.getStringExtra("summary"));
                else phone(getString(R.string.store_unverified));
            });
    private final androidx.activity.result.ActivityResultLauncher<String> permission = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(), granted -> {
                Action action = torch;
                torch = null;
                if (action == null) return;
                if (granted) execute(action);
                else phone(getString(R.string.local_camera_denied));
            });

    @Override protected void onCreate(Bundle state) {
        ChatPalette.apply(this, false);
        super.onCreate(state);
        palette = new ChatPalette(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setDecorFitsSystemWindows(false);
        setContentView(R.layout.neron_agent_chat);
        findViewById(R.id.agent_root).setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    | WindowInsets.Type.ime());
            view.setPadding(bars.left + dp(16), bars.top, bars.right + dp(16), bars.bottom + dp(8));
            scroll.post(() -> scroll.scrollTo(0, messages.getHeight()));
            return insets;
        });
        target = findViewById(R.id.agent_target);
        input = findViewById(R.id.agent_input);
        notice = findViewById(R.id.agent_notice);
        status = findViewById(R.id.agent_status);
        send = findViewById(R.id.agent_send);
        messages = findViewById(R.id.agent_messages);
        scroll = findViewById(R.id.agent_scroll);
        findViewById(R.id.agent_back).setOnClickListener(view -> finish());
        findViewById(R.id.agent_models).setOnClickListener(view -> startActivity(new Intent(this, LocalModelsActivity.class)));
        findViewById(R.id.agent_new).setOnClickListener(view -> reset());
        send.setOnClickListener(view -> {
            if (job != null) stop();
            else submit();
        });
        List<String> labels = new ArrayList<>();
        for (var model : models) labels.add(getString(R.string.agent_local, model.displayName()));
        labels.add(getString(R.string.agent_local_auto));
        labels.add(getString(R.string.agent_cloud_free));
        labels.add(getString(R.string.agent_cloud));
        target.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, labels));
        selected = Math.max(0, models.indexOf(LocalModelPreferences.selected(this)));
        target.setSelection(selected, false);
        target.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onNothingSelected(AdapterView<?> parent) {}
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (selected == position) return;
                selected = position;
                reset();
            }
        });
        reset();
    }

    private boolean automatic() { return selected == models.size(); }

    private boolean cloudFree() { return selected == models.size() + 1; }

    private boolean cloud() { return selected == models.size() + 2; }

    private void reset() {
        stop();
        session = UUID.randomUUID().toString();
        toolSession = new McpJournal.Session();
        turns.clear();
        previousModel = null;
        input.setText("");
        account = new NeronAccountChat();
        notice.setText(cloudFree() ? R.string.agent_free_remote
                : cloud() ? R.string.agent_remote : automatic() ? R.string.agent_auto_notice : R.string.agent_private);
        messages.removeAllViews();
        bubble(getString(R.string.agent_intro), false);
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private void bubble(String text, boolean user) {
        TextView line = new TextView(this);
        line.setText(text);
        line.setTextSize(16);
        line.setTextColor(palette.text);
        line.setBackgroundResource(R.drawable.neron_chat_tile);
        line.setBackgroundTintList(android.content.res.ColorStateList.valueOf(user ? palette.bubble : palette.surface));
        line.setPadding(dp(16), dp(12), dp(16), dp(12));
        line.setTextIsSelectable(true);
        var params = new LinearLayout.LayoutParams(-2, -2);
        params.gravity = user ? Gravity.END : Gravity.START;
        params.setMarginStart(user ? dp(36) : 0);
        params.setMarginEnd(user ? 0 : dp(36));
        params.bottomMargin = dp(8);
        if (messages.getChildCount() >= 60) messages.removeViewAt(0);
        messages.addView(line, params);
        scroll.post(() -> scroll.scrollTo(0, messages.getHeight()));
    }

    private void submit() {
        var trace = toolSession;
        String text = input.getText().toString().strip();
        if (text.isEmpty() || !hasWindowFocus() || target.getSelectedItemPosition() != selected) return;
        LocalCommand setting = AgentChat.quickSetting(text);
        if (setting != null) {
            input.setText("");
            bubble(text, true);
            int ticket = ++generation;
            SettingsOperations.open(this, setting, () -> generation == ticket,
                    result -> phone(getString(result.message())));
            return;
        }
        boolean addServer = LocalCommand.normalizeCommand(text).equals("добавь сервер vpnbox");
        if (addServer || LocalCommand.normalizeCommand(text).equals("подключи источник vpnbox")) {
            input.setText("");
            var secret = new EditText(this);
            secret.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
            secret.setSaveEnabled(false);
            secret.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            secret.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            var builder = new AlertDialog.Builder(this).setView(secret).setNegativeButton("Отмена", null);
            var dialog = addServer ? builder.setTitle("Ссылка сервера VPNBOX")
                    .setMessage("Ссылка будет отправлена в VPNBOX для добавления в ваш аккаунт.")
                    .setPositiveButton("Добавить", (owner, which) -> {
                        var args = new com.google.gson.JsonObject();
                        args.addProperty("link", secret.getText().toString().strip());
                        busy(true);
                        job = worker.submit(() -> {
                            try (var log = new McpJournal(this, McpJournal.Source.AGENT_CHAT, "nos_vpnbox_add_server", null, trace)) {
                                var response = log.result(com.f2p.neron.classes.device.VpnBoxTools.call(this, "nos_vpnbox_add_server", args, () -> !Thread.currentThread().isInterrupted()));
                                runOnUiThread(() -> { busy(false); phone(LocalVpn.describeBox(response)); });
                            }
                        });
                    }).create() : builder.setTitle("Ключ пользователя VPNBOX")
                    .setMessage("Введённый ключ хранится в памяти до завершения процесса или смены доступа. Ключ созданного на телефоне аккаунта хранится зашифрованным. Перед удалением убедитесь, что сможете восстановить платный доступ.")
                    .setNeutralButton("Забыть все", (owner, which) -> { VpnBoxSource.forget(this); phone("Источник и локальный ключ бесплатного аккаунта удалены."); })
                    .setPositiveButton("Сохранить", (owner, which) -> phone(VpnBoxSource.attach(this, secret.getText().toString().strip())
                            ? "Ключ принят. Доступ проверю при обновлении серверов." : "Проверьте формат ключа и Full Access." )).create();
            dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            dialog.setOnDismissListener(owner -> secret.setText(""));
            dialog.show();
            return;
        }
        var schedule = LocalSchedule.parse(text);
        String vpn = schedule == null ? LocalVpn.direct(text) : "SCHEDULE";
        if (vpn != null) {
            input.setText("");
            bubble(vpn.equals("REPAIR") ? "Проверить и обновить серверы Xray" : vpn.equals("PROBE") ? "Проверить VLESS-ссылки" : vpn.equals("CONFIG_WRITE") ? "Изменить конфиг Xray" : text, true);
            int turn = ++generation;
            busy(true);
            job = worker.submit(() -> {
                String report = schedule != null ? schedule.execute(this) : LocalVpn.execute(this, vpn, text, McpJournal.Source.AGENT_CHAT, trace);
                runOnUiThread(() -> {
                    if (turn != generation) return;
                    busy(false);
                    phone(report);
                });
            });
            return;
        }
        if (text.length() > 1200) { input.setError("Не более 1200 символов для сообщения"); return; }
        String shortcut = switch (LocalCommand.normalizeCommand(text)) {
            case "включи vpn", "включи впн", "включи vpnbox", "vpn on" -> "vpnbox.on";
            case "выключи vpn", "выключи впн", "выключи vpnbox", "vpn off" -> "vpnbox.off";
            default -> null;
        };
        if (shortcut != null) {
            input.setText("");
            bubble(text, true);
            com.f2p.neron.classes.device.ShortcutRunner.local(this, worker, shortcut, this::phone);
            return;
        }
        String band = HotspotTools.requestedBand(text);
        if (band != null) {
            input.setText("");
            bubble(text, true);
            phone(HotspotSettingsActivity.bandMessage(band));
            HotspotSettingsActivity.openSettings(this, null, band);
            return;
        }
        String newName = HotspotTools.requestedName(text);
        if (newName != null) {
            if (!HotspotTools.validName(newName)) {
                phone("Имя точки доступа должно занимать от 1 до 32 байт UTF-8, без управляющих символов и пробелов по краям.");
                return;
            }
            input.setText("");
            bubble(text, true);
            phone("Проверьте имя «" + newName + "» и нажмите ОК в настройках. Устройства могут отключиться.");
            HotspotSettingsActivity.openSettings(this, newName, null);
            return;
        }
        String hotspot = HotspotTools.command(text);
        if (hotspot != null) {
            input.setText("");
            bubble(text, true);
            if (hotspot.equals("clients")) {
                com.f2p.neron.classes.device.HandsService.showHotspotCount(this, this::phone);
                return;
            }
            try {
                startActivity(HotspotTools.prompt(this, hotspot, "hotspot-" + java.util.UUID.randomUUID()));
            } catch (RuntimeException unavailable) { phone("Управление раздачей недоступно."); }
            return;
        }
        String health = PhoneHealth.request(text);
        boolean terminal = text.equals("/exec") || text.startsWith("/exec ");
        if (health != null || terminal) {
            input.setText("");
            bubble(text, true);
            if ("repair".equals(health)) {
                startActivity(new Intent(this, RepairActivity.class).putExtra("issued", android.os.SystemClock.elapsedRealtime()));
                return;
            }
            int check = ++generation;
            busy(true);
            job = worker.submit(() -> {
                String report;
                try {
                    report = terminal ? PhoneRuntime.terminal(this, text.substring(5), trace)
                            : PhoneHealth.report(PhoneHealth.diagnose(this, health));
                } catch (Exception unavailable) {
                    if (unavailable instanceof InterruptedException) Thread.currentThread().interrupt();
                    report = terminal ? "Команда недоступна. Примеры: /exec df -h, /exec uname -m, /exec uptime | wc."
                            : "Диагностика недоступна.";
                }
                String output = report;
                runOnUiThread(() -> {
                    if (check != generation) return;
                    busy(false);
                    phone(output);
                });
            });
            return;
        }
        if (ApkRequest.parse(text) != null || AppSearch.Query.parse(text) != null) {
            input.setText("");
            bubble(text, true);
            stores.launch(new Intent(this, StoreActivity.class).putExtra("command", text));
            return;
        }
        Action direct = Action.direct(text);
        if (direct == null && !cloud() && !cloudFree()) {
            String calculation = LocalCalculation.evaluate(text);
            if (calculation != null) {
                input.setText("");
                bubble(text, true);
                String result = calculation.isEmpty() ? getString(R.string.agent_calculation_error) : calculation;
                bubble(result, false);
                status.setText(getString(R.string.agent_local, getString(R.string.agent_calculator)));
                remember(text, result, automatic() ? LocalModelPreferences.selected(this) : models.get(selected));
                previousModel = null;
                return;
            }
            if (!BuildConfig.LOCAL_AI_RUNTIME) {
                status.setText(R.string.local_models_runtime_disabled);
                return;
            }
            var store = new LocalModelStore(this);
            if (automatic() ? models.stream().noneMatch(store::isInstalled) : !store.isInstalled(models.get(selected))) {
                status.setText(R.string.local_ai_diagnostics_not_installed);
                return;
            }
        }
        if (direct == null && cloud() && !account.signedIn()) {
            if (account.changed()) reset();
            else NeronAccountChat.signIn(this);
            return;
        }
        input.setText("");
        bubble(text, true);
        if (direct != null) {
            if (direct == Action.BATTERY || direct == Action.TIME || direct == Action.DATE || direct == Action.STORAGE) {
                execute(direct);
            } else if ((direct == Action.LIGHT_ON || direct == Action.LIGHT_OFF) && AgentChat.quickCommand(text) != null) {
                executeOrRequestCamera(direct);
            } else confirm(direct);
            return;
        }
        int turn = ++generation;
        boolean auto = automatic();
        LocalModelSpec model = selected < models.size() ? models.get(selected) : null;
        AgentChat.CloudCall remote = call = (cloud() || cloudFree())
                ? new AgentChat.CloudCall(cloudFree()) : null;
        String thread = session, history = remote == null ? LocalChatRouter.history(turns) : "";
        NeronAccountChat chat = cloud() ? account : null;
        LocalModelSpec previous = history.isEmpty() ? null : previousModel;
        boolean textOnly = remote == null && LocalChatRouter.textOnly(history, text);
        busy(true);
        if (chat != null) {
            status.setText(R.string.dragon_sending);
            remote.onUploaded(() -> runOnUiThread(() -> {
                if (turn == generation && call == remote) status.setText(R.string.dragon_waiting);
            }));
            remote.onProgress((label, description) -> runOnUiThread(() -> {
                if (turn == generation && call == remote) status.setText(label == 0 ? description : getString(label));
            }));
        }
        job = worker.submit(() -> {
            try {
                var local = remote == null ? local(model, previous, history, text, textOnly) : null;
                String reply = local != null ? local.text() : chat != null ? chat.send(remote, text, null, false)
                        : AgentChat.visibleReply(remote.sendFree(thread, text));
                LocalChatRouter.checkCancelled();
                if (reply.isBlank()) throw new IOException();
                String proposal = remote == null && !textOnly ? LocalVpn.proposal(text, reply) : null;
                if (proposal != null) {
                    String report = LocalVpn.execute(this, proposal, text, McpJournal.Source.AGENT_CHAT, trace);
                    runOnUiThread(() -> {
                        if (turn != generation) return;
                        busy(false);
                        phone(report);
                    });
                    return;
                }
                runOnUiThread(() -> {
                    if (turn != generation) return;
                    if (chat != null && chat.changed()) { reset(); return; }
                    busy(false);
                    if (auto) status.setText(getString(R.string.agent_local, local.model().displayName()));
                    Action action = textOnly ? null : Action.proposal(text, reply);
                    if (action != null) confirm(action);
                    else {
                        if (remote == null) {
                            previousModel = local.model();
                            remember(text, reply, previousModel);
                        }
                        bubble(reply, false);
                    }
                });
            } catch (Exception | LinkageError error) {
                if (remote == null) Log.e("AgentChat", "Local request failed", error);
                int reason = remote == null ? R.string.agent_local_error
                        : chat == null ? R.string.agent_free_error
                        : error instanceof SecurityException ? R.string.agent_auth : R.string.agent_cloud_error;
                runOnUiThread(() -> {
                    if (turn != generation) return;
                    if (chat != null && chat.changed()) { reset(); return; }
                    busy(false);
                    input.setText(text);
                    status.setText(reason);
                    if (reason == R.string.agent_auth) NeronAccountChat.signIn(this);
                });
            }
        });
    }

    private void remember(String text, String reply, LocalModelSpec model) {
        turns.add(new DragonThread.Turn(text, false, reply));
        if (turns.size() > 150) turns.remove(0);
        UUID id = UUID.fromString(session);
        worker.execute(() -> {
            try (var store = new LocalChats(this)) { store.append(id, model, text, reply); }
            catch (RuntimeException error) {
                runOnUiThread(() -> {
                    if (!isDestroyed() && id.toString().equals(session)) status.setText(R.string.dragon_save_error);
                });
            }
        });
    }

    private LocalChatRouter.Answer local(LocalModelSpec manual, LocalModelSpec previous, String history,
                                         String text, boolean textOnly) throws Exception {
        try (LocalAiRuntime runtime = new LocalAiRuntime(getApplicationContext())) {
            var engine = runtime.engine();
            String prompt = LocalChatRouter.prompt(history, text);
            LocalChatRouter.Generator generate = model -> {
                if (!model.equals(engine.loadedModel())) runtime.load(model);
                LocalChatRouter.checkCancelled();
                engine.setSystemPrompt(textOnly ? "Return only the requested answer. Follow the requested language and format."
                        : LocalVpn.chatInstructions(text));
                return engine.generateBlocking(prompt + model.promptSuffix(), 256);
            };
            if (manual != null) return new LocalChatRouter.Answer(manual, AgentChat.visibleReply(generate.generate(manual)));
            return LocalChatRouter.answer(text, previous, model -> runtime.store().isInstalled(model)
                    && LocalResourceGuard.check(this, model).allowed(), () -> {
                var router = LocalModelCatalog.QWEN3_06B;
                runtime.load(router);
                LocalChatRouter.checkCancelled();
                return engine.chooseField(LocalChatRouter.CLASSIFY, text + router.promptSuffix(), 2);
            }, generate);
        }
    }

    private void confirm(Action action) {
        if (isFinishing() || isDestroyed()) return;
        String label = getResources().getStringArray(R.array.agent_actions)[action.ordinal()];
        confirmation = new AlertDialog.Builder(this).setTitle(R.string.agent_confirm).setMessage(label)
                .setPositiveButton(R.string.agent_allow, (dialog, which) -> executeOrRequestCamera(action))
                .setNegativeButton(android.R.string.cancel, (dialog, which) -> phone(getString(R.string.agent_cancelled)))
                .setOnCancelListener(dialog -> phone(getString(R.string.agent_cancelled))).show();
        confirmation.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }

    private void executeOrRequestCamera(Action action) {
        if ((action == Action.LIGHT_ON || action == Action.LIGHT_OFF)
                && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            torch = action;
            permission.launch(Manifest.permission.CAMERA);
        } else execute(action);
    }

    private void execute(Action action) {
        if (action == Action.APPS || action == Action.ALARM) {
            startActivity(new Intent(this, action == Action.APPS ? AppManagerActivity.class : AlarmActivity.class));
            phone(getString(R.string.agent_opened));
            return;
        }
        int turn = ++generation;
        busy(true);
        job = worker.submit(() -> {
            var result = LocalTools.executeTool(this, UUID.randomUUID(), LocalCommand.valueOf(action.name()), McpJournal.Source.AGENT_CHAT, toolSession);
            runOnUiThread(() -> {
                if (turn != generation) return;
                busy(false);
                phone(result.text());
            });
        });
    }

    private void phone(String text) { bubble(getString(R.string.agent_phone, text), false); }

    private void busy(boolean active) {
        if (!active) { job = null; call = null; }
        target.setEnabled(!active);
        input.setEnabled(!active);
        findViewById(R.id.agent_models).setEnabled(!active);
        send.setText(active ? R.string.agent_stop : R.string.agent_send);
        status.setText(active ? getString(R.string.agent_wait) : "");
    }

    private void stop() {
        generation++;
        if (confirmation != null) confirmation.dismiss();
        torch = null;
        if (job != null) job.cancel(true);
        if (call != null) call.cancel();
        busy(false);
    }

    @Override protected void onResume() {
        super.onResume();
        if (account != null && account.changed()) reset();
    }

    @Override protected void onStop() {
        stop();
        super.onStop();
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
