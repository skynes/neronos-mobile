package net.skynes.neronos;

import android.app.AlarmManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Non-exported. Only explicit immutable alarm intents and Android lifecycle events. */
public final class AlarmReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (action == null) return;
        AlarmBook book = new AlarmBook(context);
        if (Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED.equals(action)) {
            if (!book.entries().isEmpty()) {
                book.createChannel();
                book.restore();
            }
            return;
        }
        try {
            if (action.startsWith(AlarmBook.FIRE)) book.fire(Long.parseLong(action.substring(AlarmBook.FIRE.length())));
            else if (action.startsWith(AlarmBook.DISMISS)) {
                book.dismiss(Long.parseLong(action.substring(AlarmBook.DISMISS.length())));
            }
        } catch (NumberFormatException ignored) {
            // Malformed internal intent.
        }
    }
}
