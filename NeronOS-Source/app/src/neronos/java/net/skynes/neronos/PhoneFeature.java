package net.skynes.neronos;

import com.f2p.neron.R;

enum PhoneFeature {
    CATALOG(R.string.features_title, 0, null,
            "полезные функции", "полезные функции телефона", "фишки телефона", "фишки", "функции телефона",
            "какие есть полезные функции", "какие есть фишки", "phone features", "useful features"),
    QUICK_TAP(R.string.feature_tap, R.string.feature_tap_info, null,
            "quick tap", "quick tap на телефоне", "двойное постукивание", "постукивание по крышке",
            "двойное постукивание по задней крышке", "двойной тап по крышке", "back tap"),
    SHADE(R.string.feature_shade, R.string.feature_shade_info, "android.settings.action.ONE_HANDED_SETTINGS",
            "свайп вниз", "свайп для шторки", "открытие шторки свайпом", "swipe for notifications"),
    SNOOZE(R.string.feature_snooze, R.string.feature_snooze_info, "android.settings.NOTIFICATION_SETTINGS",
            "отложить уведомление", "отложенные уведомления", "откладывание уведомлений", "notification snoozing", "notification snooze"),
    ATTENTION(R.string.feature_attention, R.string.feature_attention_info, "android.settings.SCREEN_TIMEOUT_SETTINGS",
            "screen attention", "внимание к экрану", "внимание к экрану телефона", "контроль внимания", "не гасить экран пока я смотрю"),
    COOLDOWN(R.string.feature_cooldown, R.string.feature_cooldown_info, "android.settings.NOTIFICATION_SETTINGS",
            "notification cooldown", "приглушение уведомлений", "затихание уведомлений", "охлаждение уведомлений"),
    HISTORY(R.string.feature_history, R.string.feature_history_info, "android.settings.NOTIFICATION_HISTORY",
            "история уведомлений", "историю уведомлений", "notification history"),
    ONE_HAND(R.string.feature_hand, R.string.feature_hand_info, "android.settings.action.ONE_HANDED_SETTINGS",
            "управление одной рукой", "режим одной руки", "one-handed mode"),
    NIGHT(R.string.feature_night, R.string.feature_night_info, "android.settings.NIGHT_DISPLAY_SETTINGS",
            "ночной свет", "ночная подсветка", "ночную подсветку", "night light"),
    FLASH(R.string.feature_flash, R.string.feature_flash_info, "android.settings.FLASH_NOTIFICATIONS_SETTINGS",
            "вспышка при уведомлениях", "вспышку при уведомлениях", "flash notifications"),
    BRIGHTNESS(R.string.feature_brightness, R.string.feature_brightness_info, "android.settings.DISPLAY_SETTINGS",
            "автояркость", "адаптивная яркость", "адаптивную яркость", "adaptive brightness"),
    SLEEP(R.string.feature_sleep, R.string.feature_sleep_info, "android.settings.DISPLAY_SETTINGS",
            "двойной тап для выключения экрана", "выключение экрана двойным касанием", "double tap to sleep"),
    EDGE(R.string.feature_edge, R.string.feature_edge_info, Pages.BUTTONS,
            "длинный свайп", "длинный свайп от края", "предыдущее приложение", "long edge swipe", "previous app"),
    PULLDOWN(R.string.feature_pulldown, R.string.feature_pulldown_info, Pages.BAR,
            "быстрая шторка", "быструю шторку", "шторка справа", "быстрые настройки справа", "quick pulldown"),
    SLIDER(R.string.feature_slider, R.string.feature_slider_info, Pages.BAR,
            "ползунок яркости", "яркость в шторке", "яркость первым свайпом", "brightness slider"),
    CHARGING(R.string.feature_charging, R.string.feature_charging_info, Pages.LINEAGE + ".CHARGING_CONTROL_SETTINGS",
            "адаптивная зарядка", "адаптивную зарядку", "зарядка по будильнику", "зарядку по будильнику", "adaptive charging", "charging control"),
    CLOCK(R.string.feature_clock, R.string.feature_clock_info, Pages.BAR,
            "скрытие часов", "скрытие часов на рабочем столе", "часы на рабочем столе", "hide clock", "auto hide clock"),
    TRAFFIC(R.string.feature_traffic, R.string.feature_traffic_info, Pages.BAR,
            "скорость сети", "скорость интернета", "индикатор трафика", "network traffic", "network speed"),
    SECONDS(R.string.feature_seconds, R.string.feature_seconds_info, Pages.BAR,
            "секунды", "секунды на часах", "секунды в строке состояния", "clock seconds"),
    PERCENT(R.string.feature_percent, R.string.feature_percent_info, Pages.BAR,
            "процент заряда", "заряд в процентах", "проценты батареи", "battery percentage"),
    TORCH(R.string.feature_torch, R.string.feature_torch_info, Pages.BUTTONS,
            "фонарик кнопкой питания", "фонарик кнопкой включения", "power button torch", "long press for torch"),
    PARTIAL(R.string.feature_partial, R.string.feature_partial_info, Pages.BUTTONS,
            "частичный скриншот", "снимок части экрана", "частичный снимок экрана", "partial screenshot"),
    CURSOR(R.string.feature_cursor, R.string.feature_cursor_info, Pages.BUTTONS,
            "курсор кнопками громкости", "управление курсором", "keyboard cursor control"),
    ANSWER(R.string.feature_answer, R.string.feature_answer_info, Pages.BUTTONS,
            "ответ кнопкой громкости", "ответ на звонок кнопкой громкости", "answer with volume buttons"),
    TRACKS(R.string.feature_tracks, R.string.feature_tracks_info, Pages.BUTTONS,
            "переключение треков", "треки кнопками громкости", "volume button playback"),
    SWAP(R.string.feature_swap, R.string.feature_swap_info, Pages.BUTTONS,
            "кнопки громкости при повороте", "смена кнопок громкости", "swap volume buttons"),
    PANEL(R.string.feature_panel, R.string.feature_panel_info, Pages.BUTTONS,
            "громкость слева", "панель громкости слева", "volume panel on left"),
    PROFILES(R.string.feature_profiles, R.string.feature_profiles_info, Pages.LINEAGE + ".PROFILES_SETTINGS",
            "системные профили", "профили системы", "system profiles"),
    LIVE_DISPLAY(R.string.feature_live_display, R.string.feature_live_display_info, Pages.LINEAGE + ".LIVEDISPLAY_SETTINGS",
            "livedisplay", "live display", "калибровка цветов", "калибровку цветов"),
    TOUCH(R.string.feature_touch, R.string.feature_touch_info, "android.settings.DISPLAY_SETTINGS",
            "чувствительность экрана", "повышенная чувствительность экрана", "high touch sensitivity"),
    LOCK_ROTATION(R.string.feature_lock_rotation, R.string.feature_lock_rotation_info, "android.settings.LOCK_SCREEN_SETTINGS",
            "поворот экрана блокировки", "rotate lock screen"),
    VISUALIZER(R.string.feature_visualizer, R.string.feature_visualizer_info, "android.settings.LOCK_SCREEN_SETTINGS",
            "визуализация музыки", "визуализацию музыки", "визуализатор на экране блокировки", "lock screen visualizer");

    private static class Pages {
        static final String LINEAGE = "org.lineageos.lineageparts";
        static final String BAR = LINEAGE + ".STATUS_BAR_SETTINGS";
        static final String BUTTONS = LINEAGE + ".BUTTON_SETTINGS";
    }

    final int title, info;
    final String settings;
    private final String[] names;

    PhoneFeature(int title, int info, String settings, String... names) {
        this.title = title;
        this.info = info;
        this.settings = settings;
        this.names = names;
    }

    String settingsPackage() {
        if (settings == null) return null;
        return settings.startsWith(Pages.LINEAGE + ".") ? Pages.LINEAGE : "com.android.settings";
    }

    static PhoneFeature match(String text) {
        if (text == null || text.length() > 140) return null;
        String name = LocalCommand.normalizeCommand(text).replaceFirst("^(нейрон|neron),? ", "")
                .replaceFirst("^(расскажи (про|о)|что такое|как работает|как (включить|выключить|настроить)|включи|"
                        + "отключи|выключи|покажи|настрой|открой|what is|tell me about|show|open|turn on|turn off|configure) ", "");
        for (var feature : values()) {
            for (String alias : feature.names) if (alias.equals(name)) return feature;
        }
        return null;
    }
}
