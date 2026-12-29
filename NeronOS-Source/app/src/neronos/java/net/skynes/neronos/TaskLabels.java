package net.skynes.neronos;

import com.f2p.neron.R;

final class TaskLabels {
    private TaskLabels() {}

    static int action(TaskJournal.Action action) {
        return switch (action) {
            case TEST -> R.string.local_check;
            case PLAY -> R.string.local_play;
            case VOICE -> R.string.local_voice;
            case BATTERY -> R.string.local_battery;
            case TIME -> R.string.local_time;
            case DATE -> R.string.local_date;
            case STORAGE -> R.string.local_storage;
            case LIGHT_ON -> R.string.local_on;
            case LIGHT_OFF -> R.string.local_off;
            case LIGHT_CHOICE -> R.string.local_light;
            case WIFI_ON -> R.string.home_enable_wifi;
            case WIFI_OFF -> R.string.home_disable_wifi;
            case BLUETOOTH_ON -> R.string.control_bt_on;
            case BLUETOOTH_OFF -> R.string.control_bt_off;
            case DND_ON -> R.string.control_dnd_on;
            case DND_OFF -> R.string.control_dnd_off;
            case POWER_SAVE_ON -> R.string.control_power_save_on;
            case POWER_SAVE_OFF -> R.string.control_power_save_off;
            case BRIGHTNESS_UP -> R.string.control_brightness_up;
            case BRIGHTNESS_DOWN -> R.string.control_brightness_down;
            case ROTATION_ON -> R.string.control_rotation_on;
            case ROTATION_OFF -> R.string.control_rotation_off;
            case TIMEOUT_SHORT -> R.string.control_timeout_short;
            case VOLUME_UP -> R.string.control_louder;
            case VOLUME_DOWN -> R.string.control_quieter;
            case APPS -> R.string.home_apps;
            case ALARM -> R.string.alarm_channel;
            case ALARM_SET -> R.string.alarm_add;
            case ALARM_CANCEL -> R.string.alarm_remove;
            case PLAY_MUSIC -> R.string.media_play;
            case PAUSE_MUSIC -> R.string.media_pause;
            case NEXT_TRACK -> R.string.media_next;
            case PREVIOUS_TRACK -> R.string.media_previous;
            case JAZZ -> R.string.media_jazz;
            case RADIO -> R.string.media_radio;
            case MOVIE -> R.string.media_movie;
            case MANUAL -> R.string.history_manual;
            case TEXT -> R.string.history_text;
            case WEB -> R.string.history_web;
            case BATTERY_TORCH -> R.string.plan_title;
            case UNKNOWN -> R.string.local_unsupported;
        };
    }

    static int outcome(TaskJournal.Outcome result) {
        return switch (result) {
            case DONE -> R.string.local_done;
            case REQUESTED -> R.string.local_requested;
            case CHOOSER -> R.string.local_chooser;
            case DENIED -> R.string.local_denied;
            case REJECTED -> R.string.local_rejected;
            case ERROR -> R.string.local_error;
            case EXPIRED -> R.string.local_expired;
            case CANCELLED -> R.string.local_cancelled;
            case INTERRUPTED -> R.string.history_unknown;
        };
    }
}
