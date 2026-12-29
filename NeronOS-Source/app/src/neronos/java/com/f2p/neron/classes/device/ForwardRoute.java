package com.f2p.neron.classes.device;

import java.util.List;
import java.util.Map;

final class ForwardRoute {
    private static final Map<String, String> WHATSAPP = Map.of(
            "com.whatsapp.settings.ui.SettingsNotifications", "com.whatsapp:id/settings_notifications",
            "com.whatsapp.settings.ui.chats.SettingsChat", "com.whatsapp:id/settings_chat",
            "com.whatsapp.settings.ui.SettingsDataUsageActivity", "com.whatsapp:id/settings_data_usage",
            "com.whatsapp.settings.ui.accessibility.SettingsAccessibilityActivity", "com.whatsapp:id/settings_accessibility",
            "com.whatsapp.settings.ui.help.SettingsHelpActivity", "com.whatsapp:id/settings_help");

    static String whatsapp(String screen) { return WHATSAPP.get(screen); }

    static boolean navigation(String owner, String resource, String role) {
        if ("com.android.deskclock".equals(owner))
            return "com.android.deskclock:id/menu_item_settings".equals(resource);
        if (!"com.whatsapp".equals(owner) || !"android.widget.Button".equals(role) || resource == null)
            return false;
        return WHATSAPP.containsValue(resource);
    }

    static String identify(List<String> titles) {
        if (titles.size() < 2) return null;
        return switch (titles.get(0)) {
            case "Brightness" -> titles.get(1).equals("Brightness level") ? "Display" : null;
            case "Audio will play on" -> titles.get(1).equals("Media volume") ? "Sound & vibration" : null;
            case "Manage" -> titles.get(1).equals("App notifications") ? "Notifications" : null;
            case "Яркость" -> titles.get(1).equals("Уровень яркости") ? "Экран" : null;
            case "Где будет воспроизводиться аудио" -> titles.get(1).equals("Музыка, видео, игры") ? "Звук и вибрация" : null;
            case "Управление" -> titles.get(1).equals("Уведомления приложений") ? "Уведомления" : null;
            default -> null;
        };
    }

    static boolean swipe(float left, float vertical, long millis) {
        return left >= 48 && Math.abs(vertical) < left / 2 && millis >= 40 && millis <= 450;
    }
}
