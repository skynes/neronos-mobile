package net.skynes.neronos;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.Build;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import com.f2p.neron.R;
import com.f2p.neron.classes.device.UpdateChannel;

final class UpdateSettings {
    private UpdateSettings() {}

    static void show(Activity activity) {
        var labels = activity.getResources().getStringArray(R.array.update_channels);
        var channel = UpdateChannel.current(activity);
        String[] items = { activity.getString(R.string.update_channel, labels[channel.ordinal()]),
                activity.getString(R.string.own_updates), activity.getString(R.string.update_firmware) };
        new AlertDialog.Builder(activity).setTitle(R.string.neron_updates).setItems(items, (dialog, index) -> {
            if (index == 0) choose(activity, labels, channel);
            else if (index == 1) applications(activity);
            else if (!UpdateChannel.supportsOta(Build.HOST)) {
                Toast.makeText(activity, R.string.update_needs_rom, Toast.LENGTH_LONG).show();
            } else {
                try {
                    activity.startActivity(new Intent("android.settings.SYSTEM_UPDATE_SETTINGS").setPackage("org.lineageos.updater"));
                } catch (ActivityNotFoundException | SecurityException unavailable) {
                    Toast.makeText(activity, R.string.home_unavailable, Toast.LENGTH_LONG).show();
                }
            }
        }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private static void choose(Activity activity, String[] labels, UpdateChannel current) {
        new AlertDialog.Builder(activity).setTitle(R.string.update_channel_title)
                .setSingleChoiceItems(labels, current.ordinal(), (dialog, index) -> {
                    var next = UpdateChannel.values()[index];
                    dialog.dismiss();
                    if (next == current) return;
                    new AlertDialog.Builder(activity).setTitle(labels[index])
                            .setMessage(next == UpdateChannel.BETA ? R.string.update_beta_warning : R.string.update_stable_wait)
                            .setPositiveButton(R.string.update_switch, (confirm, button) -> {
                                if (next.select(activity)) {
                                    OwnUpdateJob.clearNotice(activity);
                                    show(activity);
                                } else Toast.makeText(activity, R.string.home_unavailable, Toast.LENGTH_LONG).show();
                            }).setNegativeButton(android.R.string.cancel, null).show();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private static void applications(Activity activity) {
        new AlertDialog.Builder(activity).setTitle(R.string.own_updates)
                .setSingleChoiceItems(R.array.own_update_modes, OwnUpdateJob.mode(activity).ordinal(), null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    int index = ((AlertDialog) dialog).getListView().getCheckedItemPosition();
                    if (index < 0) return;
                    var mode = OwnUpdateJob.Mode.values()[index];
                    if (!OwnUpdateJob.schedule(activity, mode, false)) {
                        Toast.makeText(activity, mode == OwnUpdateJob.Mode.AUTO ? R.string.own_update_grant
                                : R.string.own_update_requirements, Toast.LENGTH_LONG).show();
                    }
                }).setNeutralButton(R.string.own_update_now, (dialog, which) -> {
                    boolean queued = OwnUpdateJob.schedule(activity, OwnUpdateJob.Mode.MANUAL, true);
                    Toast.makeText(activity, queued ? R.string.own_update_queued : R.string.own_update_requirements,
                            Toast.LENGTH_LONG).show();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }
}
