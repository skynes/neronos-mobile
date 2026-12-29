package net.skynes.neronos;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.widget.CheckBox;
import android.widget.RemoteViews;
import android.widget.Toast;
import com.f2p.neron.R;

public final class PwaWidget extends AppWidgetProvider {
    private static final String CHANNEL = "pwa_confirm";

    static boolean alwaysAsk(Context context) {
        return context.getSharedPreferences("pwa_settings", Context.MODE_PRIVATE).getBoolean("always_ask", false);
    }

    static void settings(Activity owner) {
        var ask = new CheckBox(owner);
        ask.setText(R.string.pwa_always_ask);
        ask.setChecked(alwaysAsk(owner));
        ask.setOnCheckedChangeListener((button, checked) -> owner.getSharedPreferences("pwa_settings", Context.MODE_PRIVATE)
                .edit().putBoolean("always_ask", checked).apply());
        var dialog = new AlertDialog.Builder(owner).setTitle(R.string.pwa_channel).setMessage(R.string.pwa_modes)
                .setView(ask).setPositiveButton(android.R.string.ok, null);
        var manager = AppWidgetManager.getInstance(owner);
        if (!placed(owner) && manager.isRequestPinAppWidgetSupported()) {
            dialog.setNeutralButton(R.string.pwa_add_widget, (window, which) -> {
                if (!manager.requestPinAppWidget(new ComponentName(owner, PwaWidget.class), null, null))
                    Toast.makeText(owner, R.string.pwa_widget_manual, Toast.LENGTH_LONG).show();
            });
        }
        dialog.show();
    }

    static String confirmLocally(Context context, PwaApps.Entry app, Intent approval) {
        var manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, context.getString(R.string.pwa_channel),
                NotificationManager.IMPORTANCE_DEFAULT));
        if (!manager.areNotificationsEnabled() || manager.getNotificationChannel(CHANNEL).getImportance() == NotificationManager.IMPORTANCE_NONE)
            return "confirmation_unavailable";
        var add = new Notification.Action.Builder(null, context.getString(R.string.pwa_add), PwaApps.callback(context, approval))
                .setAuthenticationRequired(true).build();
        manager.notify(app.key(), 2, new Notification.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.ic_input_add)
                .setContentTitle(context.getString(R.string.pwa_confirm, app.name())).setContentText(app.url().getHost())
                .setTimeoutAfter(300000).addAction(add).build());
        return "confirmation_requested";
    }

    private static int[] ids(Context context) {
        return AppWidgetManager.getInstance(context).getAppWidgetIds(new ComponentName(context, PwaWidget.class));
    }

    static boolean placed(Context context) { return ids(context).length != 0; }

    static void refresh(Context context) {
        int[] widgets = ids(context);
        if (widgets.length != 0) AppWidgetManager.getInstance(context).updateAppWidget(widgets, views(context));
    }

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] widgets) {
        manager.updateAppWidget(widgets, views(context));
    }

    static RemoteViews views(Context context) {
        var views = new RemoteViews(context.getPackageName(), R.layout.pwa_widget);
        var items = new RemoteViews.RemoteCollectionItems.Builder().setViewTypeCount(1);
        for (var app : PwaApps.entries(context)) {
            var tile = new RemoteViews(context.getPackageName(), R.layout.pwa_tile);
            tile.setImageViewBitmap(R.id.pwa_icon, Bitmap.createScaledBitmap(app.icon(), 64, 64, true));
            tile.setTextViewText(R.id.pwa_label, app.name());
            tile.setContentDescription(R.id.pwa_tile, app.name() + ", " + app.url().getHost());
            tile.setOnClickFillInIntent(R.id.pwa_tile, new Intent().setData(app.launch(context).getData()));
            items.addItem(java.util.UUID.fromString(app.id()).getLeastSignificantBits(), tile);
        }
        var launch = new Intent(context, PwaActivity.class).setAction(Intent.ACTION_VIEW)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT | Intent.FLAG_ACTIVITY_NEW_TASK);
        views.setPendingIntentTemplate(R.id.pwa_grid, PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_MUTABLE));
        views.setEmptyView(R.id.pwa_grid, R.id.pwa_empty);
        views.setRemoteAdapter(R.id.pwa_grid, items.build());
        return views;
    }
}
