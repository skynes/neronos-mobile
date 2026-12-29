package com.f2p.neron.classes.device;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.WindowManager;
import android.widget.*;
import java.util.concurrent.*;

public final class TvActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile boolean visible;
    private boolean working;
    private TvRemote remote;
    private TextView status;
    private LinearLayout paired, found;
    private AlertDialog dialog;
    private TvPairing request;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        remote = new TvRemote(this);
        var scroll = new ScrollView(this);
        var content = column();
        int inset = (int) (20 * getResources().getDisplayMetrics().density);
        content.setPadding(inset, inset * 2, inset, inset * 2);
        scroll.addView(content);
        setContentView(scroll);
        label(content, "Пульт ТВ", 26);
        label(content, "Samsung · LG webOS · Android TV · Google TV\nПодключитесь к одной доверенной сети Wi-Fi без VPN. Код вводите только здесь.", 16);
        status = label(content, "", 16);
        paired = column();
        content.addView(paired);
        button(content, "Найти телевизоры", this::discover);
        found = column();
        content.addView(found);
        render();
        if (getIntent().getAction() != null) {
            request = TvPairing.take(getIntent().getAction());
            if (request == null || getSystemService(android.app.KeyguardManager.class).isKeyguardLocked()) { finish(); return; }
            var target = request.target;
            dialog = new AlertDialog.Builder(this).setTitle("Разрешить управление агенту?")
                    .setMessage(target.protocol() + " · " + target.name() + "\n" + target.address().getHostAddress()
                            + "\nПосле сопряжения Нерон сможет управлять этим ТВ в Full Access.")
                    .setPositiveButton("Подключить", (item, which) -> pair(target, request))
                    .setNegativeButton("Отмена", (item, which) -> finish())
                    .setOnCancelListener(item -> finish()).create();
            dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            dialog.show();
        }
    }

    @Override protected void onStart() {
        super.onStart();
        visible = true;
        if (request == null && remote.devices().isEmpty()) discover();
    }

    @Override protected void onStop() {
        visible = false;
        if (request != null) request.finish("cancelled", null);
        if (dialog != null) dialog.cancel();
        super.onStop();
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    private LinearLayout column() {
        var layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView label(LinearLayout layout, String text, int size) {
        var view = new TextView(this);
        view.setTextSize(size);
        view.setText(text);
        view.setPadding(0, 12, 0, 16);
        layout.addView(view);
        return view;
    }

    private void button(LinearLayout layout, String text, Runnable action) {
        var view = new Button(this);
        view.setText(text);
        view.setAllCaps(false);
        view.setOnClickListener(ignored -> { if (!working) action.run(); });
        if (layout.getOrientation() == LinearLayout.HORIZONTAL) layout.addView(view, new LinearLayout.LayoutParams(0, -2, 1));
        else layout.addView(view);
    }

    private void run(String message, Callable<Runnable> task) {
        if (working) return;
        working = true;
        status.setText(message);
        worker.execute(() -> {
            try {
                var completed = task.call();
                runOnUiThread(() -> { if (!isDestroyed()) completed.run(); });
            } catch (Exception failure) {
                runOnUiThread(() -> status.setText(failure instanceof CancellationException ? "Отменено" :
                        "Проверьте Wi-Fi, разрешение сетевого управления на ТВ и подтверждение сопряжения."));
            } finally { runOnUiThread(() -> working = false); }
        });
    }

    private void discover() {
        found.removeAllViews();
        run("Поиск телевизоров…", () -> {
            var results = remote.discover();
            return () -> {
                status.setText(results.isEmpty() ? "Телевизоры не найдены. Включите ТВ и повторите поиск." : "Выберите телевизор для сопряжения");
                for (var target : results) button(found, target.protocol() + " · " + target.name() + " · " + target.address().getHostAddress(), () -> pair(target, null));
            };
        });
    }

    private void pair(TvRemote.Found target, TvPairing job) {
        run(target.protocol().equals("androidtv") ? "Подключение…" : "Подтвердите подключение на телевизоре", () -> {
            try {
                String id = remote.pair(target, this::code, () -> visible && (job == null || job.valid()), job != null);
                if (job != null && !job.finish("paired", id)) {
                    remote.forget(id);
                    throw new CancellationException();
                }
                return () -> {
                    found.removeAllViews();
                    status.setText(job == null ? "Сопряжено. Доступ агента выключен." : "Сопряжено. Доступ агента включён.");
                    render();
                };
            } catch (Exception failure) {
                if (job != null) job.finish(failure instanceof CancellationException ? "cancelled" : "failed", null);
                throw failure;
            }
        });
    }

    private String code() throws Exception {
        var answer = new CompletableFuture<String>();
        runOnUiThread(() -> {
            if (!visible) { answer.cancel(false); return; }
            var input = new EditText(this);
            input.setSaveEnabled(false);
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
            dialog = new AlertDialog.Builder(this).setTitle("6 символов с экрана ТВ").setView(input)
                    .setPositiveButton("Подключить", (item, which) -> answer.complete(input.getText().toString()))
                    .setNegativeButton("Отмена", (item, which) -> answer.cancel(false))
                    .setOnCancelListener(item -> answer.cancel(false)).create();
            dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            dialog.show();
        });
        try { return answer.get(60, TimeUnit.SECONDS); }
        finally { runOnUiThread(() -> { if (dialog != null) dialog.dismiss(); }); }
    }

    private void render() {
        paired.removeAllViews();
        for (var device : remote.devices()) {
            label(paired, device.protocol() + " · " + device.name(), 20);
            var toggle = new CheckBox(this);
            toggle.setText("Разрешить агенту · Full Access");
            toggle.setChecked(device.agent());
            toggle.setOnCheckedChangeListener((view, allowed) -> remote.enable(device.id(), allowed));
            paired.addView(toggle);
            row(device.id(), "Вкл.", "power_on", "Статус", "status", "Выкл.", "power_off");
            row(device.id(), "Звук −", "volume_down", "Mute", "mute_toggle", "Звук +", "volume_up");
            row(device.id(), "Канал −", "channel_down", "Вход", "input", "Канал +", "channel_up");
            row(device.id(), "Назад", "back", "↑", "up", "Домой", "home");
            row(device.id(), "←", "left", "OK", "ok", "→", "right");
            row(device.id(), "Пауза", "pause", "↓", "down", "Пуск", "play");
            button(paired, remote.wakeAddress(device.id()).isEmpty() ? "Настроить включение · Wake-on-LAN" : "Wake-on-LAN · адрес сохранён", () -> {
                var mac = new EditText(this);
                mac.setText(remote.wakeAddress(device.id()));
                mac.setSaveEnabled(false);
                mac.setHint("00:11:22:33:44:55");
                dialog = new AlertDialog.Builder(this).setTitle("MAC сетевого адаптера ТВ")
                        .setMessage("Разрешите сетевое включение на ТВ. Пустое поле удалит настройку.").setView(mac)
                        .setNegativeButton("Отмена", null).setPositiveButton("Сохранить", (item, which) -> {
                            try { remote.wakeAddress(device.id(), mac.getText().toString().trim()); status.setText("Настройка сохранена"); render(); }
                            catch (IllegalArgumentException invalid) { status.setText("Неверный MAC-адрес"); }
                        }).show();
            });
            button(paired, "Забыть телевизор", () -> run("Удаление…", () -> {
                remote.forget(device.id());
                return () -> { status.setText("Ключ удалён с телефона"); render(); };
            }));
        }
    }

    private void row(String id, String... keys) {
        var row = new LinearLayout(this);
        paired.addView(row);
        for (int index = 0; index < keys.length; index += 2) {
            String action = keys[index + 1];
            button(row, keys[index], () -> run("Связь с ТВ…", () -> {
                var reply = remote.control(id, action, () -> visible);
                return () -> status.setText(switch (reply.status()) {
                    case "reported", "unchanged" -> Boolean.TRUE.equals(reply.on()) ? "ТВ включён" : "ТВ в режиме ожидания";
                    case "sent" -> "Команда отправлена";
                    case "connected" -> "Пульт подключён. Питание не подтверждено";
                    case "wake_sent" -> "Пакет пробуждения отправлен";
                    case "unsupported" -> "Команда недоступна. Для включения настройте Wake-on-LAN";
                    case "standby" -> "Сначала включите ТВ";
                    case "busy" -> "Пульт занят";
                    default -> "ТВ недоступен. Проверьте сеть и при необходимости повторите сопряжение.";
                });
            }));
        }
    }
}
