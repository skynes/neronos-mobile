package net.skynes.neronos;

import android.content.Context;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import com.f2p.neron.R;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Set;
import java.util.function.Consumer;

final class WidgetSettings {
    private final AlertDialog dialog;
    private final LinearLayout form;
    private final ArrayList<Runnable> collect = new ArrayList<>();

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException();
    }

    private static String label(JsonElement value) {
        require(value.getAsJsonPrimitive().isString() && !value.getAsString().isBlank()
                && value.getAsString().matches("[^\\p{Cc}\\p{Cf}]{1,48}"));
        return value.getAsString();
    }

    private static int integer(JsonElement value) {
        require(value.getAsJsonPrimitive().isNumber() && value.getAsString().matches("-?[0-9]{1,6}"));
        return value.getAsInt();
    }

    static void validate(JsonObject layer) {
        var fields = layer.getAsJsonObject("settings");
        require(fields.size() <= 6);
        for (var key : fields.keySet()) {
            var spec = fields.getAsJsonObject(key);
            var value = layer.getAsJsonObject("state").getAsJsonPrimitive(key);
            label(spec.get("label"));
            if (value.isBoolean()) require(spec.keySet().equals(Set.of("label")));
            else if (value.isNumber()) {
                require(spec.keySet().equals(Set.of("label", "min", "max")));
                int min = integer(spec.get("min")), max = integer(spec.get("max"));
                require(min < max && max - min <= 1000 && integer(value) >= min && integer(value) <= max);
            } else {
                require(spec.keySet().equals(Set.of("label", "choices")));
                var options = spec.getAsJsonArray("choices");
                require(options.size() >= 2 && options.size() <= 12 && options.contains(value));
                var unique = new java.util.HashSet<String>();
                for (var option : options) require(unique.add(label(option)));
            }
        }
    }

    WidgetSettings(Context context, JsonObject source, Consumer<JsonObject> save) {
        var scroll = new ScrollView(context);
        form = new LinearLayout(context);
        form.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(20 * context.getResources().getDisplayMetrics().density);
        form.setPadding(padding, padding / 2, padding, padding / 2);
        scroll.addView(form);
        var patch = new JsonObject();
        var changed = new JsonObject();
        int opacity = HomeScenes.num(source, "opacity", 100);
        slider(context.getString(R.string.scene_opacity), Math.min(10, opacity), 100, opacity, value -> {
            if (value != opacity) patch.addProperty("opacity", value);
        });
        if (source.has("settings")) {
            var fields = source.getAsJsonObject("settings");
            for (String key : fields.keySet()) {
                var spec = fields.getAsJsonObject(key);
                var value = source.getAsJsonObject("state").getAsJsonPrimitive(key);
                String name = label(spec.get("label"));
                if (value.isBoolean()) {
                    var toggle = new CheckBox(context);
                    toggle.setText(name);
                    toggle.setChecked(value.getAsBoolean());
                    form.addView(toggle);
                    collect.add(() -> changed.addProperty(key, toggle.isChecked()));
                } else if (value.isNumber()) {
                    slider(name, integer(spec.get("min")), integer(spec.get("max")), integer(value),
                            number -> changed.addProperty(key, number));
                } else {
                    var options = new ArrayList<String>();
                    for (var item : spec.getAsJsonArray("choices")) options.add(label(item));
                    var title = new TextView(context);
                    title.setText(name);
                    form.addView(title);
                    var choice = new Spinner(context);
                    choice.setContentDescription(name);
                    var adapter = new ArrayAdapter<>(context, android.R.layout.simple_spinner_item, options);
                    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
                    choice.setAdapter(adapter);
                    choice.setSelection(options.indexOf(value.getAsString()));
                    form.addView(choice);
                    collect.add(() -> changed.addProperty(key, options.get(choice.getSelectedItemPosition())));
                }
            }
        }
        dialog = new AlertDialog.Builder(context).setTitle(R.string.scene_settings).setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (owner, which) -> {
                    collect.forEach(Runnable::run);
                    changed.entrySet().removeIf(entry -> entry.getValue().equals(source.getAsJsonObject("state").get(entry.getKey())));
                    if (changed.size() > 0) patch.add("state", changed);
                    save.accept(patch);
                }).create();
    }

    private void slider(String name, int min, int max, int current, java.util.function.IntConsumer setter) {
        var title = new TextView(form.getContext());
        var slider = new SeekBar(form.getContext());
        slider.setContentDescription(name);
        slider.setMax(max - min);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar view, int progress, boolean fromUser) {
                title.setText(name + " · " + (min + progress));
            }
            @Override public void onStartTrackingTouch(SeekBar view) {}
            @Override public void onStopTrackingTouch(SeekBar view) {}
        });
        title.setText(name + " · " + current);
        slider.setProgress(current - min);
        form.addView(title);
        form.addView(slider);
        collect.add(() -> setter.accept(min + slider.getProgress()));
    }

    void show() { dialog.show(); }
    void dismiss() { dialog.dismiss(); }
}
