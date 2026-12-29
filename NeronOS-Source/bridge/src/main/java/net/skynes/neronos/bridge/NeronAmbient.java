package net.skynes.neronos.bridge;

import android.app.AlarmManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Display;
import android.view.View;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

public final class NeronAmbient extends BroadcastReceiver implements DisplayManager.DisplayListener {
    public static final String CONFIG = "neron_ambient_v1";
    public static final String STATE = "neron_ambient_status_v1";
    public static final String WEATHER = "neron_ambient_weather_v1";
    public static final List<String> FIELDS = List.of("profile", "normal", "night", "charging", "night_hours");
    private static final String DEFAULT = "auto|clock:56:FFFFFF:always:center;date:16:CCCCCC:always:center;mascot:42:95CCFF:always:center;status:16:FFFFFF:always:center;progress:12:95CCFF:active:center;weather:16:CCCCCC:idle:center|clock:32:AA4444:always:center|clock:48:FFFFFF:always:center;status:16:95CCFF:always:center;battery:18:CCCCCC:always:center|23:00-07:00";
    private static final String TIME = "(?:[01][0-9]|2[0-3]):[0-5][0-9]";
    private static final String ROW = "(clock|date|mascot|status|progress|battery|alarm|weather|line):([1-7][0-9]|80):[0-9a-fA-F]{6}:(always|idle|active|charging):(left|center|right)";

    public static boolean isLayout(String key) {
        return key.equals("normal") || key.equals("night") || key.equals("charging");
    }

    public static boolean validChange(String key, String value) {
        if (value == null || value.length() > 280) return false;
        if (key.equals("profile")) return value.matches("normal|night|charging|stock|auto|reset|undo");
        if (key.equals("night_hours")) return value.matches(TIME + "-" + TIME);
        if (!isLayout(key)) return false;
        String[] rows = value.split(";", -1);
        if (rows.length > 8) return false;
        HashSet<String> kinds = new HashSet<>();
        for (String row : rows) {
            if (!row.matches(ROW) || !kinds.add(row.substring(0, row.indexOf(':')))) return false;
        }
        return true;
    }

    private static String[] parse(String raw) {
        if (raw == null || raw.length() > 1000) return null;
        String[] fields = raw.split("[|]", -1);
        if (fields.length != FIELDS.size() || fields[0].matches("reset|undo")) return null;
        for (int index = 0; index < fields.length; index++) {
            if (!validChange(FIELDS.get(index), fields[index])) return null;
        }
        return fields;
    }

    public static String[] config(String raw) {
        if (raw == null) return DEFAULT.split("[|]");
        String[] fields = raw.length() > 2100 ? null : parse(raw.split("~", 2)[0]);
        if (fields != null) return fields;
        fields = DEFAULT.split("[|]");
        fields[0] = "stock";
        return fields;
    }

    public static String edit(String raw, String key, String value) {
        if (!validChange(key, value)) return null;
        String[] fields = config(raw);
        String before = String.join("|", fields);
        if (value.equals("undo")) {
            if (raw == null || raw.length() > 2100 || !raw.contains("~")) return null;
            String previous = raw.split("~", 2)[1];
            return parse(previous) == null ? null : previous;
        }
        if (value.equals("reset")) return DEFAULT + "~" + before;
        fields[FIELDS.indexOf(key)] = value;
        return String.join("|", fields) + "~" + before;
    }

    public static String layout(String[] fields, String time, boolean charging) {
        String profile = fields[0];
        if (profile.equals("stock")) return null;
        if (!profile.equals("auto")) return fields[FIELDS.indexOf(profile)];
        String start = fields[4].substring(0, 5), end = fields[4].substring(6);
        boolean after = time.compareTo(start) >= 0, before = time.compareTo(end) < 0;
        boolean night = start.compareTo(end) > 0 ? after || before : after && before;
        return fields[night ? 2 : charging ? 3 : 1];
    }

    private static final java.util.Set<NeronAmbient> displays = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    public static void timeTick() {
        for (NeronAmbient display : displays) display.host.invalidate();
    }

    private final View host;
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ContentObserver observer = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { refresh(); }
    };
    private String[] fields;
    private String state = "idle";
    private String current;
    private String temperature;
    private int battery = -1;
    private boolean charging;
    private boolean attached;
    private boolean enabled;
    private String rows;
    private String alarm;
    private DateFormat clock;
    private String weather;

    public NeronAmbient(View host) {
        this.host = host;
        context = host.getContext();
    }

    public void attach() {
        if (attached) return;
        attached = true;
        displays.add(this);
        var resolver = context.getContentResolver();
        for (String key : List.of(CONFIG, STATE, WEATHER, "doze_always_on")) {
            resolver.registerContentObserver(Settings.Secure.getUriFor(key), false, observer);
        }
        context.getSystemService(DisplayManager.class).registerDisplayListener(this, main);
        IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        filter.addAction(Intent.ACTION_TIME_TICK);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        filter.addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED);
        context.registerReceiver(this, filter, Context.RECEIVER_NOT_EXPORTED);
        refresh();
    }

    public void detach() {
        if (!attached) return;
        attached = false;
        displays.remove(this);
        context.unregisterReceiver(this);
        context.getContentResolver().unregisterContentObserver(observer);
        context.getSystemService(DisplayManager.class).unregisterDisplayListener(this);
        rows = null;
    }

    private void refresh() {
        if (!attached) return;
        try {
            var resolver = context.getContentResolver();
            enabled = Settings.Secure.getInt(resolver, "doze_always_on", 1) == 1;
            fields = config(Settings.Secure.getString(resolver, CONFIG));
            state = Settings.Secure.getString(resolver, STATE);
            weather = Settings.Secure.getString(resolver, WEATHER);
            refreshTime();
        } catch (RuntimeException unavailable) {
            fields = null;
        }
        host.invalidate();
    }

    private void refreshTime() {
        DateFormat format = android.text.format.DateFormat.getTimeFormat(context);
        clock = format;
        var next = context.getSystemService(AlarmManager.class).getNextAlarmClock();
        alarm = next == null ? null : "◷ " + format.format(new Date(next.getTriggerTime()));
    }

    @Override public void onReceive(Context source, Intent event) {
        if (Intent.ACTION_BATTERY_CHANGED.equals(event.getAction())) {
            int scale = event.getIntExtra("scale", 0), level = event.getIntExtra("level", -1);
            battery = scale > 0 && level >= 0 ? level * 100 / scale : -1;
            charging = event.getIntExtra("plugged", 0) != 0;
        } else {
            try { refreshTime(); }
            catch (RuntimeException unavailable) { clock = null; }
        }
        host.invalidate();
    }

    @Override public void onDisplayAdded(int id) {}
    @Override public void onDisplayRemoved(int id) {}
    @Override public void onDisplayChanged(int id) {
        if (id == Display.DEFAULT_DISPLAY) host.invalidate();
    }

    public boolean prepare() {
        Display display = host.getDisplay();
        if (!attached || !enabled || fields == null || display == null || display.getDisplayId() != Display.DEFAULT_DISPLAY) return false;
        int mode = display.getState();
        if (mode != Display.STATE_DOZE && mode != Display.STATE_DOZE_SUSPEND) return false;
        if (clock == null || host.getWidth() <= 0 || host.getHeight() <= 0) return false;
        long now = System.currentTimeMillis();
        String layout = layout(fields, new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date(now)), charging);
        current = statusAt(state, now);
        temperature = temperatureAt(weather, now);
        rows = visibleRows(layout, current, battery, charging, alarm, temperature);
        return rows != null;
    }

    static String statusAt(String event, long now) {
        if (event == null || event.length() > 27 || !event.matches("[0-9]{1,13}/(working:[1-9][0-9]?:[1-9][0-9]?|done|error|waiting|paused|idle)")) return "idle";
        String[] parts = event.split("/");
        long remaining = Long.parseLong(parts[0]) - now;
        if (remaining <= 0 || remaining > (parts[1].equals("done") ? 60000 : 300000)) return "idle";
        if (parts[1].startsWith("working:")) {
            String[] steps = parts[1].split(":");
            int total = Integer.parseInt(steps[2]);
            if (total > 16 || Integer.parseInt(steps[1]) > total) return "idle";
        }
        return parts[1];
    }

    static String temperatureAt(String value, long now) {
        if (value == null || value.length() > 17 || !value.matches("[0-9]{13}/-?[0-9]{1,2}")) return null;
        long age = now - Long.parseLong(value.substring(0, 13));
        int degrees = Integer.parseInt(value.substring(14));
        return age >= 0 && age < 5400000 && degrees >= -90 && degrees <= 65 ? degrees + " °C" : null;
    }

    static String visibleRows(String layout, String state, int battery, boolean charging, String alarm, String weather) {
        if (layout == null) return null;
        boolean working = state.startsWith("working:");
        boolean active = working || state.equals("waiting");
        StringBuilder visible = new StringBuilder();
        for (String item : layout.split(";")) {
            String[] row = item.split(":");
            if (row[2].equals("000000")) continue;
            if (row[3].equals("active") && !active || row[3].equals("idle") && active
                    || row[3].equals("charging") && !charging) continue;
            if (row[0].equals("progress") && !working || row[0].equals("weather") && weather == null
                    || row[0].equals("alarm") && alarm == null || row[0].equals("battery") && battery < 0) continue;
            if (visible.length() > 0) visible.append(';');
            visible.append(item);
        }
        return visible.length() == 0 ? null : visible.toString();
    }

    public void render(Canvas canvas) {
        float density = host.getResources().getDisplayMetrics().density;
        long minute = SystemClock.elapsedRealtime() / 60000;
        canvas.save();
        canvas.translate((minute % 9 - 4) * density, ((minute * 5) % 11 - 5) * density);
        paintRows(canvas, host.getWidth(), Math.round(host.getHeight() * .56f), density, rows,
                current, battery, charging, clock.format(new Date()), alarm, temperature);
        canvas.restore();
    }

    public static void draw(Canvas canvas, int width, int height, float density, String rows,
                            String state, int battery, boolean charging, boolean preview) {
        String weather = preview ? "+18 °C" : null;
        String visible = visibleRows(rows, state, battery, charging, "◷ 07:30", weather);
        if (visible != null) paintRows(canvas, width, height, density, visible, state, battery, charging,
                "12:34", "◷ 07:30", weather);
    }

    private static void paintRows(Canvas canvas, int width, int height, float density, String rows,
            String state, int battery, boolean charging, String clock, String alarm, String weather) {
        boolean active = state.startsWith("working") || state.equals("waiting");
        boolean russian = Locale.getDefault().getLanguage().equals("ru");
        String[] steps = state.split(":");
        String status = switch (steps[0]) {
            case "working" -> (russian ? "Нерон работает · " : "Working · ") + steps[1] + "/" + steps[2];
            case "waiting" -> russian ? "Нужно подтверждение" : "Needs confirmation";
            case "paused" -> russian ? "Пауза" : "Paused";
            case "done" -> russian ? "Готово" : "Done";
            case "error" -> russian ? "Нужно внимание" : "Needs attention";
            default -> russian ? "Нерон отдыхает" : "Neron is resting";
        };
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        String[] items = rows.split(";");
        float total = 0;
        for (String item : items) total += Integer.parseInt(item.split(":")[1]) + 10;
        float unit = Math.min(density, height * .68f / total);
        float top = (height - total * unit) / 2;
        for (String item : items) {
            String[] row = item.split(":");
            float size = Integer.parseInt(row[1]) * unit;
            float center = top + size / 2;
            paint.setColor(Color.parseColor("#" + row[2]));
            paint.setAlpha(185);
            paint.setStyle(Paint.Style.FILL);
            paint.setTextSize(size);
            String text = switch (row[0]) {
                case "clock" -> clock;
                case "status" -> status;
                case "date" -> new SimpleDateFormat("EEE, d MMM", Locale.getDefault()).format(new Date());
                case "battery" -> battery < 0 ? null : (charging ? "⚡ " : "") + battery + "%";
                case "alarm" -> alarm;
                case "weather" -> weather;
                default -> null;
            };
            float span = row[0].equals("mascot") ? size : width * .42f;
            if (text != null) {
                paint.setTextSize(size * Math.min(1f, width * .78f / Math.max(1f, paint.measureText(text))));
                span = paint.measureText(text);
            }
            float left = switch (row[4]) {
                case "left" -> width * .1f;
                case "right" -> width * .9f - span;
                default -> (width - span) / 2;
            };
            if (text != null) {
                canvas.drawText(text, left, center - (paint.ascent() + paint.descent()) / 2, paint);
            } else if (row[0].equals("mascot")) {
                drawDragon(canvas, paint, left, top, size, active);
            } else if (row[0].equals("line") || row[0].equals("progress") && steps.length == 3) {
                paint.setStrokeWidth(Math.max(1f, unit));
                canvas.drawLine(left, center, left + span, center, paint);
                if (row[0].equals("progress")) {
                    float completed = (Integer.parseInt(steps[1]) - 1f) / Integer.parseInt(steps[2]);
                    paint.setStrokeWidth(4 * unit);
                    canvas.drawLine(left, center, left + span * Math.min(1, completed), center, paint);
                }
            } else continue;
            top += size + 10 * unit;
        }
    }

    private static void drawDragon(Canvas canvas, Paint paint, float left, float top, float size, boolean active) {
        int saved = canvas.save();
        canvas.translate(left + size / 2, top);
        canvas.scale(size / 100, size / 100);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(4);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        Path cheek = new Path();
        cheek.moveTo(0, 23);
        cheek.quadTo(9, 22, 16, 26);
        cheek.quadTo(28, 19, 32, 5);
        cheek.quadTo(37, 20, 30, 34);
        cheek.lineTo(47, 30);
        cheek.lineTo(38, 47);
        cheek.cubicTo(47, 68, 29, 93, 0, 93);
        for (int side = 0; side < 2; side++) {
            canvas.drawPath(cheek, paint);
            if (active) canvas.drawOval(14, 47, 23, 60, paint);
            else canvas.drawArc(10, 44, 27, 58, 15, 150, false, paint);
            canvas.drawLine(7, 74, 9, 76, paint);
            canvas.scale(-1, 1);
        }
        canvas.restoreToCount(saved);
        paint.setStrokeCap(Paint.Cap.BUTT);
    }
}
