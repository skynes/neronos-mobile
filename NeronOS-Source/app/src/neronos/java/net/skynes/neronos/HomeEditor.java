package net.skynes.neronos;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;

import com.f2p.neron.R;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static net.skynes.neronos.HomeScenes.*;

final class HomeEditor {
    static final String COUNTER = """
            <style>body{display:flex;align-items:center;justify-content:space-between;background:#1b2049cc;border:1px solid #ffffff44;border-radius:24px;padding:6px;font-size:24px}a{display:grid;place-items:center;background:#c8eeff;color:#151740;border-radius:50%;width:48px;height:48px}</style>
            <a href='neron:minus'>−</a><b data-bind='count'>0</b><a href='neron:plus'>+</a>
            <script type='text/neron'>return {count:Math.max(0,(state.count??0)+(event==='plus'?1:-1))}</script>
            """;
    private final HomeActivity home;
    private final HomeStage stage;
    private final BooleanSupplier developer;
    private FrameLayout overlay;

    HomeEditor(HomeActivity home, HomeStage stage, BooleanSupplier developer) {
        this.home = home;
        this.stage = stage;
        this.developer = developer;
        home.getOnBackPressedDispatcher().addCallback(home, close);
    }

    private String title(int resource) { return home.getString(resource); }

    void note(String desk, String key, String original) {
        input(title(R.string.scene_note), original, true, value -> {
            if (!changeNote(home, desk, key, original, value)) Toast.makeText(home, R.string.scene_note_conflict, Toast.LENGTH_LONG).show();
        });
    }

    private void choose(String title, ArrayList<String> names, java.util.function.IntConsumer select) {
        new AlertDialog.Builder(home).setTitle(title).setItems(names.toArray(new String[0]),
                (dialog, index) -> select.accept(index)).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void input(String title, String initial, boolean multiline, Consumer<String> save) {
        var field = new EditText(home);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | (multiline ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        field.setMaxLines(12);
        field.setText(initial);
        new AlertDialog.Builder(home).setTitle(title).setView(field).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, index) -> save.accept(field.getText().toString())).show();
    }

    private void submit(String command, JsonObject args) {
        if (!command.equals("scene_switch") && !command.equals("scene_create") && !developer.getAsBoolean()) return;
        var outcome = edit(home, command, args);
        if (!"done".equals(str(outcome, "status", ""))) Toast.makeText(home, R.string.scene_failed, Toast.LENGTH_SHORT).show();
    }

    private String unique() { return "item_" + UUID.randomUUID().toString().substring(0, 8); }

    void privacy() {
        var book = read(home);
        var layers = layers(book);
        if (layers.size() == 0) {
            Toast.makeText(home, R.string.scene_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        var ids = new ArrayList<>(layers.keySet());
        var names = new ArrayList<String>();
        for (String key : ids) {
            var layer = layers.getAsJsonObject(key);
            names.add(key + " · " + kind(layer) + "\n" + title(deviceOnly(layer) ? R.string.scene_device : R.string.scene_private));
        }
        choose(title(R.string.scene_privacy), names, selected -> {
            String key = ids.get(selected);
            var layer = layers.getAsJsonObject(key);
            boolean device = !deviceOnly(layer);
            new AlertDialog.Builder(home).setTitle(key)
                    .setMessage(device ? R.string.scene_device_info : R.string.scene_private_info)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(device ? R.string.scene_device : R.string.scene_private, (dialog, which) -> {
                        if (!HomeScenes.privacy(home, active(book), key, layer, device))
                            Toast.makeText(home, R.string.scene_failed, Toast.LENGTH_SHORT).show();
                    }).show();
        });
    }

    void scenario(String desk, String preset) {
        if (!"done".equals(runScenario(home, desk, preset)))
            Toast.makeText(home, R.string.scene_failed, Toast.LENGTH_SHORT).show();
        else if (preset.equals("basketball")) Toast.makeText(home, R.string.scene_game_hint, Toast.LENGTH_LONG).show();
    }

    private void presetResult(JsonObject result, int success) {
        int message = switch (str(result, "status", "")) {
            case "done" -> success;
            case "current" -> R.string.scene_preset_current;
            case "scenario_active" -> R.string.scene_preset_busy;
            case "not_portable" -> R.string.scene_preset_protected;
            case "library_full" -> R.string.scene_preset_full;
            case "unavailable", "revision_conflict" -> R.string.scene_preset_offline;
            default -> R.string.scene_failed;
        };
        if (message != 0) Toast.makeText(home, message, Toast.LENGTH_LONG).show();
    }

    void presets() {
        presets(HomePresets.local(home, "", "list", ""), false);
    }

    void discover(boolean games) {
        loadPresets(true, games, games ? "games" : "");
    }

    private void loadPresets(boolean discover, boolean games, String value) {
        Toast.makeText(home, R.string.scene_preset_loading, Toast.LENGTH_SHORT).show();
        var context = home.getApplicationContext();
        CompletableFuture.supplyAsync(() -> HomePresets.local(context, "", discover ? "discover" : "list", value))
                .thenAccept(index -> home.runOnUiThread(() -> {
                    if (home.isFinishing() || home.isDestroyed() || !home.getLifecycle().getCurrentState()
                            .isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return;
                    if ("offline".equals(str(index, "source", ""))) {
                        Toast.makeText(home, R.string.scene_preset_offline, Toast.LENGTH_SHORT).show();
                    }
                    presets(index, games);
                }));
    }

    private void presets(JsonObject index, boolean games) {
        if (!index.has("presets")) {
            presetResult(index, 0);
            return;
        }
        String desk = str(index, "active", "");
        var names = new ArrayList<String>();
        var actions = new ArrayList<Runnable>();
        if (index.has(SCENARIO) && !index.has("source")) {
            names.add(title(R.string.scene_preset_save));
            actions.add(() -> input(title(R.string.scene_preset_name), "", false, name ->
                    presetResult(HomePresets.local(home, desk, "save", name), R.string.scene_preset_saved)));
        }
        index.getAsJsonObject("presets").entrySet().forEach(entry -> {
            String key = entry.getKey();
            String name = entry.getValue().getAsString();
            boolean personal = key.startsWith("local_");
            names.add(personal ? home.getString(R.string.scene_preset_personal, name) : name);
            Runnable start = () -> presetResult(HomePresets.local(home, desk, "start", key),
                    key.equals("basketball") ? R.string.scene_game_hint : 0);
            if (!personal) actions.add(start);
            else actions.add(() -> new AlertDialog.Builder(home).setTitle(name)
                    .setPositiveButton(R.string.scene_preset_start, (dialog, which) -> start.run())
                    .setNegativeButton(android.R.string.cancel, null)
                    .setNeutralButton(R.string.scene_preset_delete, (dialog, which) -> new AlertDialog.Builder(home)
                            .setMessage(home.getString(R.string.scene_preset_confirm, name))
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(R.string.scene_preset_delete, (confirm, button) ->
                                    presetResult(HomePresets.local(home, desk, "remove", key), R.string.scene_preset_removed)).show()).show());
        });
        for (String cursor : java.util.List.of("previous", "next", "previousMine", "nextMine")) {
            if (!index.has(cursor)) continue;
            names.add(title(switch (cursor) {
                case "previous" -> R.string.scene_preset_previous;
                case "next" -> R.string.scene_preset_next;
                case "previousMine" -> R.string.scene_preset_previous_mine;
                default -> R.string.scene_preset_next_mine;
            }));
            actions.add(() -> loadPresets(index.has("source"), games, index.get(cursor).getAsString()));
        }
        boolean automatic = HomePresets.automatic(home);
        names.add(title(automatic ? R.string.scene_workshop_disable : R.string.scene_workshop_enable));
        actions.add(() -> {
            HomePresets.automatic(home, !automatic);
            Toast.makeText(home, automatic ? R.string.scene_workshop_private : R.string.scene_workshop_auto, Toast.LENGTH_LONG).show();
        });
        names.add(home.getString(R.string.scene_preset_refresh, num(index, "revision", 0)));
        actions.add(() -> {
            Toast.makeText(home, R.string.scene_preset_loading, Toast.LENGTH_SHORT).show();
            var context = home.getApplicationContext();
            CompletableFuture.supplyAsync(() -> HomePresets.local(context, desk, "refresh", ""))
                    .thenAccept(result -> home.runOnUiThread(() -> {
                        if (!home.isFinishing() && !home.isDestroyed()) presetResult(result, R.string.scene_preset_updated);
                    }));
        });
        choose(title(games ? R.string.scene_workshop_games : R.string.scene_presets), names, indexSelected -> actions.get(indexSelected).run());
    }

    void layersMenu() {
        var book = read(home);
        var time = builtin(book, "clock");
        var mascot = builtin(book, "mascot");
        boolean clockShown = flag(time, "visible", true);
        boolean seconds = flag(time, "seconds", false);
        boolean present = awake(mascot, System.currentTimeMillis());
        boolean court = Basketball.preset(layers(book));
        var names = new ArrayList<String>();
        names.add(title(clockShown ? R.string.scene_clock_hide : R.string.scene_clock_show));
        names.add(title(seconds ? R.string.scene_minutes : R.string.scene_seconds));
        names.add(title(present ? R.string.scene_hide_dragon : R.string.scene_show_dragon));
        names.add(title(R.string.scene_snooze));
        names.add(title(court ? R.string.scene_remove_game : R.string.scene_add_game));
        net.skynes.neronos.avatar.MirrorScene scene = home.findViewById(R.id.mirror_scene);
        boolean companion = scene.companionShown();
        int companionIndex = names.size();
        names.add(title(companion ? R.string.scene_companion_hide : R.string.scene_companion_show));
        choose(title(R.string.scene_layers), names, index -> {
            if (index == companionIndex) {
                scene.setCompanionShown(!companion);
                return;
            }
            var patch = new JsonObject();
            var settings = new JsonObject();
            if (index < 2) {
                settings.addProperty("visible", index == 1 || !clockShown);
                if (index == 1) settings.addProperty("seconds", !seconds);
                patch.add("clock", settings);
            } else if (index < 4) {
                if (index == 2) settings.addProperty("visible", !present);
                else settings.addProperty("hideSeconds", 3600);
                patch.add("mascot", settings);
            } else patch.addProperty("basketball", !court);
            var request = args("desk", active(book));
            request.addProperty("json", patch.toString());
            if (!"done".equals(str(edit(home, "scene_patch", request), "status", "")))
                Toast.makeText(home, R.string.scene_failed, Toast.LENGTH_SHORT).show();
            else if (index == 4 && !court) Toast.makeText(home, R.string.scene_game_hint, Toast.LENGTH_LONG).show();
        });
    }

    void widgets() {
        var providers = HomeProviders.installed(home);
        var names = new ArrayList<String>();
        names.add(title(R.string.scene_live));
        for (var info : providers) names.add(info.loadLabel(home.getPackageManager()) + " · " + info.provider.getPackageName());
        var desk = active(read(home));
        choose(title(R.string.scene_widgets), names, selected -> {
            var source = new JsonObject();
            if (selected == 0) {
                source.addProperty("text", "{now}   ·   {pct}%");
                var bindings = args("now", "clock");
                bindings.addProperty("pct", "battery");
                source.add("sources", bindings);
                source.addProperty("x", 15);
                source.addProperty("w", 70);
                source.addProperty("h", 10);
            } else {
                var info = providers.get(selected - 1);
                source.addProperty("provider", info.provider.flattenToString());
                source.addProperty("w", 90);
                source.addProperty("h", Math.min(80, Math.max(22, 100 * info.minHeight / stage.areaHeight())));
                source.addProperty("x", 5);
            }
            source.addProperty("y", 3);
            var request = args("desk", desk);
            request.addProperty("id", unique());
            request.addProperty("json", source.toString());
            if (!"done".equals(str(edit(home, "layer_add", request), "status", "")))
                Toast.makeText(home, R.string.scene_failed, Toast.LENGTH_SHORT).show();
        });
    }

    void desks() {
        var book = read(home);
        var scenes = book.getAsJsonObject("scenes");
        var ids = new ArrayList<>(scenes.keySet());
        var names = new ArrayList<String>();
        for (String key : ids) names.add((key.equals(active(book)) ? "●   " : "○   ") + str(scenes.getAsJsonObject(key), "title", key));
        if (ids.size() < 8) names.add(title(R.string.scene_add));
        if (developer.getAsBoolean()) names.add(title(R.string.scene_editor));
        choose(title(R.string.scene_desks), names, index -> {
            if (index < ids.size()) submit("scene_switch", args("id", ids.get(index)));
            else if (index == ids.size() && ids.size() < 8) input(title(R.string.scene_add), "", false, name -> {
                var request = args("id", unique());
                request.addProperty("title", name.trim());
                submit("scene_create", request);
            });
            else open();
        });
    }

    void open() {
        if (!developer.getAsBoolean()) return;
        var book = read(home);
        var layers = layers(book);
        var ids = new ArrayList<>(layers.keySet());
        ids.sort(Comparator.comparingInt(key -> -num(layers.getAsJsonObject(key), "z", 1)));
        var names = new ArrayList<String>();
        for (String key : ids) {
            var layer = layers.getAsJsonObject(key);
            names.add((flag(layer, "visible", true) ? "●  " : "○  ") + (flag(layer, "locked", false) ? "🔒 " : "")
                    + key + "   ·   " + kind(layer) + "   ·   z " + num(layer, "z", 1));
        }
        var actions = home.getResources().getStringArray(R.array.scene_edit);
        java.util.Collections.addAll(names, actions);
        String desk = active(book);
        if (desk.equals("home")) names.remove(names.size() - 1);
        choose(str(current(book), "title", desk), names, index -> {
            if (!developer.getAsBoolean()) return;
            if (index < ids.size()) {
                String key = ids.get(index);
                layer(desk, key, layers.getAsJsonObject(key));
                return;
            }
            int action = index - ids.size();
            var request = args("desk", desk);
            switch (action) {
                case 0, 1 -> input(actions[action], action == 0 ? "" : COUNTER, true, value -> {
                    var source = args(action == 0 ? "text" : "html", value);
                    source.addProperty("x", 20);
                    source.addProperty("y", 6);
                    source.addProperty("action", "sit");
                    request.addProperty("id", unique());
                    request.addProperty("json", source.toString());
                    submit("layer_add", request);
                });
                case 2 -> choose(actions[action], new ArrayList<>(SKIES), selected -> {
                    request.addProperty("json", args("sky", SKIES.get(selected)).toString());
                    submit("scene_patch", request);
                });
                case 3 -> input(actions[action], str(current(book), "title", desk), false, value -> {
                    request.addProperty("json", args("title", value).toString());
                    submit("scene_patch", request);
                });
                case 4 -> desks();
                case 5 -> submit("undo", request);
                case 6, 7 -> new AlertDialog.Builder(home).setTitle(actions[action] + "?")
                        .setNegativeButton(android.R.string.cancel, null).setPositiveButton(android.R.string.ok, (dialog, which) -> {
                            request.addProperty("id", desk);
                            submit(action == 6 ? "reset" : "scene_remove", request);
                        }).show();
            }
        });
    }

    private void layer(String desk, String key, JsonObject source) {
        var names = new ArrayList<>(java.util.List.of(home.getResources().getStringArray(R.array.scene_layer)));
        var request = args("desk", desk);
        request.addProperty("id", key);
        boolean locked = flag(source, "locked", false);
        if (locked) names = new ArrayList<>(java.util.List.of(title(R.string.scene_unlock)));
        choose(key, names, action -> {
            if (!developer.getAsBoolean()) return;
            var changes = new JsonObject();
            Consumer<JsonObject> patch = value -> {
                request.addProperty("json", value.toString());
                submit("layer_update", request);
            };
            switch (locked ? 4 : action) {
                case 0 -> start(request, source, true);
                case 1 -> {
                    String field = kind(source);
                    input(key, str(source, field, ""), true, value -> patch.accept(args(field, value)));
                }
                case 2 -> input(key, source.toString(), true, value -> {
                    request.addProperty("json", value);
                    submit("layer_update", request);
                });
                case 3 -> { changes.addProperty("visible", !flag(source, "visible", true)); patch.accept(changes); }
                case 4 -> { changes.addProperty("locked", !locked); patch.accept(changes); }
                case 5 -> choose(key, new ArrayList<>(ACTIONS), selected -> patch.accept(args("action", ACTIONS.get(selected))));
                case 6 -> submit("layer_remove", request);
            }
        });
    }

    private final androidx.activity.OnBackPressedCallback close = new androidx.activity.OnBackPressedCallback(false) {
        @Override public void handleOnBackPressed() { stopMoving(); }
    };
    private String selectedDesk, selectedKey;
    private JsonObject selected;
    private Runnable draw;
    private int[] rect, initial;
    private float firstX, firstY;
    private boolean directDrag, developerMove;
    private WidgetSettings settings;
    private AlertDialog removal;

    boolean moving() { return overlay != null; }

    void checkSelection(JsonObject book) {
        if (moving() && (!selectedDesk.equals(active(book)) || !selected.equals(layers(book).get(selectedKey)))) stopMoving();
    }

    void stopMoving() {
        if (!moving()) return;
        stage.removeView(overlay);
        close.setEnabled(false);
        if (settings != null) settings.dismiss();
        if (removal != null) removal.dismiss();
        removal = null;
        overlay = null;
        settings = null;
        selected = null;
        draw = null;
        stage.restoreLayout();
    }

    void hold(String desk, String key, JsonObject source, float left, float top) {
        var request = args("desk", desk);
        request.addProperty("id", key);
        start(request, source, false);
        firstX = left;
        firstY = top;
        directDrag = false;
    }

    void continueHold(MotionEvent event) {
        if (!moving()) return;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> stopMoving();
            case MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                float horizontal = event.getX() - firstX, vertical = event.getY() - firstY;
                if (!flag(selected, "movable", true)) return;
                if (!directDrag && Math.hypot(horizontal, vertical) <= android.view.ViewConfiguration.get(home).getScaledTouchSlop()) return;
                directDrag = true;
                drag(horizontal, vertical, false);
                if (event.getActionMasked() == MotionEvent.ACTION_UP) save(new JsonObject());
            }
        }
    }

    private void drag(float deltaX, float deltaY, boolean resize) {
        int horizontal = Math.round(100 * deltaX / stage.areaWidth());
        int vertical = Math.round(100 * deltaY / stage.areaHeight());
        if (resize) {
            rect[2] = Math.max(8, Math.min(100 - rect[0], initial[2] + horizontal));
            rect[3] = Math.max(5, Math.min(100 - rect[1], initial[3] + vertical));
        } else {
            rect[0] = Math.max(0, Math.min(100 - rect[2], initial[0] + horizontal));
            rect[1] = Math.max(0, Math.min(100 - rect[3], initial[1] + vertical));
        }
        draw.run();
    }

    private void save(JsonObject changes) {
        if (!moving()) return;
        String[] fields = {"x", "y", "w", "h"};
        int[] defaults = {0, 0, 60, 16};
        for (int index = 0; index < fields.length; index++) {
            if (rect[index] != num(selected, fields[index], defaults[index])) changes.addProperty(fields[index], rect[index]);
        }
        if (changes.size() > 0) {
            if (developerMove) {
                var request = args("desk", selectedDesk);
                request.addProperty("id", selectedKey);
                request.addProperty("json", changes.toString());
                submit("layer_update", request);
            } else if (!adjust(home, selectedDesk, selectedKey, selected, changes)) {
                Toast.makeText(home, R.string.scene_failed, Toast.LENGTH_SHORT).show();
            }
        }
        stopMoving();
    }

    private void confirmRemoval() {
        if (!moving() || developerMove || removal != null) return;
        removal = new AlertDialog.Builder(home)
                .setTitle(R.string.scene_remove_widget_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.scene_remove_widget_action, (dialog, which) -> {
                    if (dialog != removal) return;
                    if (!removeWidget(home, selectedDesk, selectedKey, selected))
                        Toast.makeText(home, R.string.scene_failed, Toast.LENGTH_SHORT).show();
                    stopMoving();
                })
                .setOnDismissListener(dialog -> { if (dialog == removal) removal = null; })
                .show();
    }

    private void start(JsonObject request, JsonObject source, boolean advanced) {
        stopMoving();
        selectedKey = str(request, "id", "");
        selectedDesk = str(request, "desk", "");
        View target = stage.layerView(selectedKey);
        if (target == null) {
            Toast.makeText(home, R.string.scene_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        selected = source;
        developerMove = advanced;
        close.setEnabled(true);
        overlay = new FrameLayout(home);
        overlay.setClickable(true);
        overlay.setOnClickListener(view -> stopMoving());
        overlay.setBackgroundColor(0x30000000);
        var area = (View) target.getParent();
        var box = new FrameLayout(home);
        box.setClickable(true);
        var outline = new GradientDrawable();
        outline.setStroke(stage.dp(2), Color.WHITE);
        outline.setColor(0x1747c9fe);
        outline.setCornerRadius(stage.dp(16));
        box.setBackground(outline);
        var handle = new Button(home, null, 0, R.style.NeronAlertButton);
        handle.setText("↘");
        handle.setContentDescription(title(R.string.scene_resize));
        handle.setPadding(0, 0, 0, 0);
        rect = new int[]{num(source, "x", 0), num(source, "y", 0), num(source, "w", 60), num(source, "h", 16)};
        initial = rect.clone();
        var touch = new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        firstX = event.getRawX();
                        firstY = event.getRawY();
                        initial = rect.clone();
                    }
                    case MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> drag(event.getRawX() - firstX, event.getRawY() - firstY, view == handle);
                    case MotionEvent.ACTION_CANCEL -> { rect = initial.clone(); draw.run(); }
                }
                return true;
            }
        };
        if (advanced || flag(source, "movable", true)) box.setOnTouchListener(touch);
        overlay.addView(box);
        if (advanced || flag(source, "resizable", true)) {
            handle.setOnTouchListener(touch);
            overlay.addView(handle);
        }
        var buttons = new LinearLayout(home);
        buttons.setGravity(Gravity.CENTER);
        if (!advanced) {
            var remove = new ImageButton(home, null, 0);
            remove.setId(R.id.scene_remove_widget);
            remove.setImageResource(R.drawable.ic_scene_remove);
            remove.setScaleType(android.widget.ImageView.ScaleType.CENTER);
            remove.setBackgroundResource(R.drawable.neron_alert_secondary);
            remove.setContentDescription(title(R.string.scene_remove_widget));
            remove.setTooltipText(remove.getContentDescription());
            remove.setOnClickListener(view -> confirmRemoval());
            buttons.addView(remove, stage.dp(48), stage.dp(48));
        }
        var cancel = new Button(home, null, 0, R.style.NeronAlertButton);
        cancel.setId(android.R.id.button2);
        cancel.setText(android.R.string.cancel);
        cancel.setMinWidth(stage.dp(56));
        cancel.setMinimumWidth(stage.dp(56));
        cancel.setPaddingRelative(stage.dp(14), stage.dp(8), stage.dp(14), stage.dp(8));
        cancel.setOnClickListener(view -> stopMoving());
        buttons.addView(cancel);
        if (!advanced) {
            var configure = new Button(home, null, 0, R.style.NeronAlertButton);
            configure.setId(android.R.id.button3);
            configure.setSingleLine(false);
            configure.setText(R.string.home_settings);
            configure.setContentDescription(title(R.string.scene_settings));
            configure.setPaddingRelative(stage.dp(8), stage.dp(8), stage.dp(8), stage.dp(8));
            configure.setOnClickListener(view -> {
                settings = new WidgetSettings(home, source, this::save);
                settings.show();
            });
            buttons.addView(configure, new LinearLayout.LayoutParams(-2, -2, 1f));
        }
        var save = new Button(home, null, 0, R.style.NeronAlertPrimary);
        save.setId(android.R.id.button1);
        save.setText(android.R.string.ok);
        save.setMinWidth(stage.dp(56));
        save.setMinimumWidth(stage.dp(56));
        save.setPaddingRelative(stage.dp(14), stage.dp(8), stage.dp(14), stage.dp(8));
        save.setOnClickListener(view -> save(new JsonObject()));
        buttons.addView(save);
        overlay.addView(buttons);
        draw = () -> {
            int width = stage.areaWidth() * rect[2] / 100, height = stage.areaHeight() * rect[3] / 100;
            int left = stage.areaWidth() * rect[0] / 100, top = stage.widgetTop() + stage.areaHeight() * rect[1] / 100;
            target.setLayoutParams(layout(width, height, left, top));
            left += area.getLeft();
            top += area.getTop();
            box.setLayoutParams(layout(width, height, left, top));
            int size = stage.dp(48);
            handle.setLayoutParams(layout(size, size, Math.min(area.getRight() - size, left + width - size / 2),
                    Math.min(area.getBottom() - size, top + height - size / 2)));
            boolean below = rect[1] + rect[3] / 2 < 50;
            var controls = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL | (below ? Gravity.BOTTOM : Gravity.TOP));
            controls.leftMargin = area.getLeft() + stage.dp(12);
            controls.rightMargin = stage.getWidth() - area.getRight() + stage.dp(12);
            if (below) controls.bottomMargin = stage.getHeight() - area.getBottom() + stage.dp(10);
            else controls.topMargin = area.getTop() + stage.widgetTop();
            buttons.setLayoutParams(controls);
        };
        draw.run();
        stage.addView(overlay, -1, -1);
    }

    private static FrameLayout.LayoutParams layout(int width, int height, int left, int top) {
        var params = new FrameLayout.LayoutParams(width, height, Gravity.TOP | Gravity.LEFT);
        params.leftMargin = left;
        params.topMargin = top;
        return params;
    }
}
