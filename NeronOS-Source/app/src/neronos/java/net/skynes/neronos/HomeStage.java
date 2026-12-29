package net.skynes.neronos;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextClock;
import android.widget.TextView;

import com.f2p.neron.R;
import com.google.gson.JsonObject;
import net.skynes.neronos.avatar.MirrorScene;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.BooleanSupplier;

import static net.skynes.neronos.HomeScenes.*;

public final class HomeStage extends FrameLayout {
    private MirrorScene dragon;
    private TextClock clock;
    private int dragonZ;
    private Basketball game;
    private FrameLayout front, back;
    private View tint;
    private TextView pages;
    HomeEditor editor;
    HomeProviders providers;
    private boolean resumed, shown = true;
    private Insets safe = Insets.NONE;
    private JsonObject book;
    private final LinkedHashMap<String, View> views = new LinkedHashMap<>();
    private final Runnable render = this::render;
    private final Runnable hold = this::beginPlacement;
    private String candidate;
    private float downX, downY;
    private long downTime;
    private boolean holding;
    private final HomeSources inputs = new HomeSources();
    private final Runnable tick = this::refreshSources;
    private final SharedPreferences.OnSharedPreferenceChangeListener changed = (store, key) -> {
        if (HomeSources.WEATHER_TIME.equals(key) || HomeSources.WEATHER_C.equals(key)) refreshSources();
        if (BOOK.equals(key) || SCENARIO.equals(key)) {
            removeCallbacks(render);
            post(render);
        }
    };

    public HomeStage(Context context, AttributeSet attrs) { super(context, attrs); }

    void bind(HomeActivity activity, BooleanSupplier developer) {
        editor = new HomeEditor(activity, this, developer);
        providers = new HomeProviders(activity, () -> post(render));
        front = findViewById(R.id.scene_front);
        back = findViewById(R.id.scene_back);
        tint = findViewById(R.id.scene_tint);
        pages = activity.findViewById(R.id.scene_pages);
        pages.setOnClickListener(view -> {
            if (book == null) return;
            if (temporary(book)) editor.scenario(active(book), "stop");
            else editor.desks();
        });
        dragon = findViewById(R.id.mirror_scene);
        clock = findViewById(R.id.mirror_clock);
        game = new Basketball(this, dragon);
        dragon.setDesks(this::turn, (left, top) -> hit(back, left, top, false),
                (left, top) -> hit(front, left, top, true) || hit(back, left, top, true), this::explore);
    }

    int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    void safeArea(Insets insets) {
        safe = insets;
        for (var group : List.of(front, back)) {
            var params = (LayoutParams) group.getLayoutParams();
            params.setMargins(safe.left, safe.top, safe.right, safe.bottom + dp(90));
            group.setLayoutParams(params);
        }
        if (book != null) render();
    }

    int areaWidth() { return Math.max(1, getWidth() - safe.left - safe.right); }
    int widgetTop() { return dp(108); }
    int areaHeight() { return Math.max(1, getHeight() - safe.top - safe.bottom - dp(198)); }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        if (book != null) post(render);
    }

    void resume() {
        resumed = true;
        providers.start();
        prefs(getContext()).registerOnSharedPreferenceChangeListener(changed);
        if (shown) { attach(this); render(); }
    }

    void pause() {
        resumed = false;
        providers.stop();
        prefs(getContext()).unregisterOnSharedPreferenceChangeListener(changed);
        detach(this);
        removeCallbacks(render);
        editor.stopMoving();
        clear();
        book = null;
    }

    void setShown(boolean value) {
        if (shown == value) return;
        shown = value;
        if (shown && resumed) { attach(this); render(); }
        else { detach(this); clear(); }
    }

    private void clear() {
        cancelHold();
        holding = false;
        editor.stopMoving();
        removeCallbacks(tick);
        game.clear();
        for (View view : views.values()) remove(view);
        views.clear();
    }

    private void remove(View view) {
        if (view.getParent() instanceof FrameLayout group) group.removeView(view);
        if (view instanceof HomeWidget widget) widget.dispose();
    }

    private void turn(int direction) {
        if (book == null) return;
        var ids = new ArrayList<>(book.getAsJsonObject("scenes").keySet());
        int next = ids.indexOf(active(book)) + direction;
        if (next >= 0 && next < ids.size()) edit(getContext(), "scene_switch", args("id", ids.get(next)));
    }

    private void render() {
        removeCallbacks(render);
        if (!resumed || !shown) return;
        JsonObject next = read(getContext());
        if (!next.equals(book)) {
            cancelHold();
            editor.checkSelection(next);
        }
        var ids = new ArrayList<>(next.getAsJsonObject("scenes").keySet());
        int index = ids.indexOf(active(next));
        int direction = 0;
        if (book != null && !active(book).equals(active(next))) {
            direction = index > ids.indexOf(active(book)) ? 1 : -1;
            editor.stopMoving();
            clear();
        }
        book = next;
        if (!temporary(book)) providers.prune(book);
        String title = current(book).get("title").getAsString();
        StringBuilder dots = new StringBuilder();
        for (int position = 0; position < ids.size(); position++) dots.append(position == index ? " ● " : " · ");
        String end = getContext().getString(R.string.scene_end);
        pages.setText(temporary(book) ? "×   " + end : ids.size() == 1 ? "" : dots.toString());
        pages.setContentDescription((temporary(book) ? end : getContext().getString(R.string.scene_desks)) + ": " + title);
        tint.setBackgroundColor(switch (str(current(book), "sky", "")) {
            case "aurora" -> 0x64008078;
            case "night" -> 0x95040722;
            case "rose" -> 0x60ae355b;
            default -> 0;
        });
        var sources = layers(book);
        var mascot = builtin(book, "mascot");
        var time = builtin(book, "clock");
        long now = System.currentTimeMillis();
        dragonZ = num(mascot, "z", 0);
        dragon.setLayer(awake(mascot, now), flag(mascot, "interactive", true));
        List<String> keys = new ArrayList<>(sources.keySet());
        long expiry = wakeAt(mascot) > now ? wakeAt(mascot) : Long.MAX_VALUE;
        for (String key : keys) expiry = Math.min(expiry, until(sources.getAsJsonObject(key)));
        if (expiry != Long.MAX_VALUE) postDelayed(render, Math.max(1, Math.min(60000, expiry - now)));
        keys.removeIf(key -> !flag(sources.getAsJsonObject(key), "visible", true));
        keys.sort(Comparator.comparingInt(key -> num(sources.getAsJsonObject(key), "z", 1)));
        for (String key : new ArrayList<>(views.keySet())) {
            if (!keys.contains(key)) remove(views.remove(key));
        }
        boolean placed = false;
        for (String key : keys) {
            var layer = sources.getAsJsonObject(key);
            if (!placed && num(layer, "z", 1) > num(time, "z", 10)) {
                showClock(time);
                placed = true;
            }
            show(key, layer);
        }
        if (!placed) showClock(time);
        game.bind(sources, views);
        refreshSources();
        if (direction != 0) {
            dragon.cross(direction);
            pages.announceForAccessibility(title);
            if (ValueAnimator.areAnimatorsEnabled()) {
                for (View view : List.of(front, back, tint)) {
                    view.animate().cancel();
                    view.setTranslationX(direction * getWidth());
                    view.animate().translationX(0).setDuration(320).start();
                }
            }
        }
    }

    private void showClock(JsonObject layer) {
        FrameLayout group = num(layer, "z", 10) < dragonZ ? back : front;
        if (clock.getParent() != group) {
            ((FrameLayout) clock.getParent()).removeView(clock);
            group.addView(clock);
        }
        clock.bringToFront();
        boolean visible = flag(layer, "visible", true);
        clock.setVisibility(visible ? VISIBLE : GONE);
        if (!visible) return;
        boolean seconds = flag(layer, "seconds", false);
        clock.setFormat12Hour(seconds ? "h:mm:ss" : "h:mm");
        clock.setFormat24Hour(seconds ? "HH:mm:ss" : "HH:mm");
        clock.setTextColor(android.graphics.Color.parseColor(str(layer, "color", "#F8F7FF")));
        int size = Math.min(dp(num(layer, "size", 46)), Math.max(1, areaWidth() / (seconds ? 5 : 3)));
        clock.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size);
        int width = Math.min(areaWidth(), (int) (size * (seconds ? 4.5f : 2.9f)));
        var params = new LayoutParams(width, LayoutParams.WRAP_CONTENT, Gravity.LEFT | Gravity.TOP);
        params.leftMargin = (areaWidth() - width) * num(layer, "x", 50) / 100;
        params.topMargin = dp(12) + areaHeight() * num(layer, "y", 0) / 100;
        clock.setLayoutParams(params);
    }

    void status(int battery, Boolean charging, Boolean online) {
        inputs.status(battery, charging, online);
        refreshSources();
    }

    private void refreshSources() {
        removeCallbacks(tick);
        if (!resumed || !shown || book == null) return;
        long now = System.currentTimeMillis();
        long interval = Long.MAX_VALUE;
        for (var entry : views.entrySet()) {
            var layer = layers(book).getAsJsonObject(entry.getKey());
            if (!layer.has("sources")) continue;
            bindData(entry.getValue(), layer, now);
            long period = HomeSources.interval(layer);
            if (period > 0) interval = Math.min(interval, period);
        }
        if (interval != Long.MAX_VALUE) postDelayed(tick, interval - now % interval);
    }

    private void bindData(View view, JsonObject source, long now) {
        var state = inputs.resolve(source, prefs(getContext()), now);
        if (view instanceof HomeWidget widget) widget.update(state, touchable(source));
        else if (view instanceof TextView label) {
            String text = str(source, "text", "");
            for (var entry : state.entrySet()) {
                if (text.length() > 4096) break;
                text = text.replace("{" + entry.getKey() + "}", entry.getValue().getAsString());
            }
            text = text.substring(0, Math.min(4096, text.length()));
            if (!text.contentEquals(label.getText())) label.setText(text);
        }
    }

    private void show(String key, JsonObject source) {
        String type = kind(source);
        String identity = type + ":" + (type.equals("html") || type.equals("provider") || type.equals("sport") ? str(source, type, "") : "");
        FrameLayout group = num(source, "z", 1) < dragonZ ? back : front;
        View view = views.get(key);
        if (view != null && (!identity.equals(view.getTag()) || view.getParent() != group)) {
            remove(view);
            view = null;
        }
        if (view == null) {
            view = switch (type) {
                case "html" -> new HomeWidget(getContext(), active(book), key, str(source, type, ""));
                case "sport" -> str(source, type, "").equals("ball") ? game.new Ball() : game.new Hoop();
                case "provider" -> providers.new Tile(HomeProviders.slot(active(book), key, str(source, type, "")));
                default -> label();
            };
            view.setTag(identity);
            views.put(key, view);
            group.addView(view);
        }
        view.bringToFront();
        String action = str(source, "action", "none");
        boolean interactive = touchable(source);
        if (!source.has("sources") && (type.equals("text") || type.equals("html"))) bindData(view, source, System.currentTimeMillis());
        if (view instanceof HomeProviders.Tile tile) tile.update(interactive);
        else if (view instanceof TextView label) {
            String value = str(source, type, "");
            String desk = active(book);
            switch (type) {
                case "app", "url" -> HomeShortcut.bind(label, type, value);
                case "note" -> {
                    label.setGravity(Gravity.START | Gravity.TOP);
                    label.setTextSize(16);
                    label.setPadding(dp(16), dp(12), dp(16), dp(12));
                    label.setText(value);
                    label.setOnClickListener(pressed -> editor.note(desk, key, value));
                }
                default -> {
                    label.setOnClickListener(pressed -> act(desk, key, action));
                }
            }
            if (!interactive) label.setOnClickListener(null);
            label.setClickable(interactive);
            label.setFocusable(interactive);
        }
        view.setAlpha(num(source, "opacity", 100) / 100f);
        var params = new LayoutParams(areaWidth() * num(source, "w", 60) / 100, areaHeight() * num(source, "h", 16) / 100);
        if (view instanceof Basketball.Ball) params.width = params.height = Math.min(params.width, params.height);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.leftMargin = areaWidth() * num(source, "x", 0) / 100;
        params.topMargin = widgetTop() + areaHeight() * num(source, "y", 0) / 100;
        view.setLayoutParams(params);
    }

    private TextView label() {
        var text = new TextView(getContext());
        text.setGravity(Gravity.CENTER);
        text.setTextSize(21);
        text.setTextColor(0xfffff2d4);
        var shape = new GradientDrawable();
        shape.setCornerRadius(dp(24));
        shape.setColor(0x77201946);
        shape.setStroke(dp(1), 0x60ffffff);
        text.setBackground(shape);
        return text;
    }

    void restoreLayout() { post(render); }

    private String at(FrameLayout group, float left, float top) {
        for (int index = group.getChildCount() - 1; index >= 0; index--) {
            View view = group.getChildAt(index);
            float localX = left - group.getX() - view.getX(), localY = top - group.getY() - view.getY();
            if (localX < 0 || localY < 0 || localX >= view.getWidth() || localY >= view.getHeight()) continue;
            if (view == clock && clock.getVisibility() == VISIBLE && clock.isLongClickable()) return "@clock";
            for (var entry : views.entrySet()) if (view == entry.getValue()) {
                var layer = layers(book).getAsJsonObject(entry.getKey());
                if (adjustable(layer) || touchable(layer)) return entry.getKey();
            }
        }
        return null;
    }

    private void cancelHold() {
        removeCallbacks(hold);
        candidate = null;
    }

    private void beginPlacement() {
        if (candidate == null || !resumed || !shown || book == null || !hasWindowFocus()) return;
        String key = candidate;
        candidate = null;
        var source = layers(book).getAsJsonObject(key);
        if (!adjustable(source)) return;
        var cancel = MotionEvent.obtain(downTime, android.os.SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, downX, downY, 0);
        super.dispatchTouchEvent(cancel);
        cancel.recycle();
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        holding = true;
        editor.hold(active(book), key, source, downX, downY);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancelHold();
            holding = false;
            if (book != null && resumed && shown && !editor.moving()) {
                downX = event.getX();
                downY = event.getY();
                downTime = event.getDownTime();
                candidate = at(front, downX, downY);
                if (candidate == null && !dragon.covers(downX, downY)) candidate = at(back, downX, downY);
                if ("@clock".equals(candidate)) candidate = null;
                if (candidate != null && adjustable(layers(book).getAsJsonObject(candidate)))
                    postDelayed(hold, ViewConfiguration.getLongPressTimeout());
                else candidate = null;
            }
        } else if (holding) {
            editor.continueHold(event);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) holding = false;
            return true;
        } else if (candidate != null && (action != MotionEvent.ACTION_MOVE
                || Math.hypot(event.getX() - downX, event.getY() - downY) > ViewConfiguration.get(getContext()).getScaledTouchSlop())) {
            cancelHold();
        }
        return super.dispatchTouchEvent(event) || candidate != null;
    }

    private boolean hit(FrameLayout group, float left, float top, boolean drop) {
        if (book == null) return false;
        for (int index = group.getChildCount() - 1; index >= 0; index--) {
            View view = group.getChildAt(index);
            float localX = left - group.getX() - view.getX(), localY = top - group.getY() - view.getY();
            if (localX < 0 || localY < 0 || localX >= view.getWidth() || localY >= view.getHeight()) continue;
            if (view == clock && !drop && clock.getVisibility() == VISIBLE && clock.isLongClickable()) return true;
            for (var entry : views.entrySet()) {
                if (view != entry.getValue()) continue;
                var layer = layers(book).getAsJsonObject(entry.getKey());
                String action = str(layer, "action", "none");
                if (!drop) {
                    if (touchable(layer) || adjustable(layer)) return true;
                    continue;
                }
                if (touchable(layer) && permits(layer, "@mascot") && !action.equals("none")) {
                    act(active(book), entry.getKey(), action);
                    return true;
                }
            }
        }
        return false;
    }

    private int trip;
    private void explore() {
        if (book == null || views.isEmpty() || ++trip % 2 == 0) return;
        var targets = new ArrayList<>(views.keySet());
        String key = targets.get((trip / 2) % targets.size());
        String action = str(layers(book).getAsJsonObject(key), "action", "none");
        if (!action.equals("none")) act(active(book), key, action.equals("play") ? "visit" : action);
    }

    void act(String desk, String key, String action) {
        View view = views.get(key);
        if (book == null || !active(book).equals(desk) || view == null || action.equals("none")
                || !dragon.participates() || !permits(layers(book).getAsJsonObject(key), "@mascot")) return;
        if (view instanceof Basketball.Ball && action.equals("play")) {
            game.pass();
            return;
        }
        var parent = (View) view.getParent();
        float top = parent.getY() + view.getY();
        dragon.interact(action, parent.getX() + view.getX() + view.getWidth() / 2f,
                action.equals("sit") ? top : top + view.getHeight() / 2f);
        if (action.equals("play")) {
            var layer = layers(book).getAsJsonObject(key);
            var state = layer.has("state") ? layer.getAsJsonObject("state") : new JsonObject();
            int stars = state.has("stars") && state.getAsJsonPrimitive("stars").isNumber() ? num(state, "stars", 0) : 0;
            var update = args("id", key);
            update.addProperty("desk", desk);
            update.addProperty("json", "{\"stars\":" + (stars + 1) + "}");
            edit(getContext(), "state_set", update);
        }
    }

    View layerView(String key) { return views.get(key); }
}
