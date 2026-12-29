package net.skynes.neronos;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.TextView;
import android.widget.Toast;
import com.f2p.neron.R;

final class HomeShortcut {
    static void bind(TextView label, String type, String value) {
        Context context = label.getContext();
        var manager = context.getPackageManager();
        boolean app = type.equals("app");
        var url = app ? null : PwaApps.startUrl(value);
        label.setTextSize(14);
        label.setMaxLines(2);
        label.setText(app ? value : "↗  " + url.getHost());
        label.setCompoundDrawables(null, null, null, null);
        if (app) {
            try {
                var info = manager.getApplicationInfo(value, 0);
                label.setText(info.loadLabel(manager));
                var icon = info.loadIcon(manager);
                int size = Math.round(34 * context.getResources().getDisplayMetrics().density);
                icon.setBounds(0, 0, size, size);
                label.setCompoundDrawables(null, icon, null, null);
            } catch (android.content.pm.PackageManager.NameNotFoundException missing) { label.setText(value); }
        }
        label.setOnClickListener(pressed -> {
            var intent = app ? manager.getLaunchIntentForPackage(value)
                    : new Intent(Intent.ACTION_VIEW, Uri.parse(url.toASCIIString())).addCategory(Intent.CATEGORY_BROWSABLE);
            try {
                if (intent != null) {
                    context.startActivity(intent);
                    return;
                }
            } catch (android.content.ActivityNotFoundException | SecurityException unavailable) { }
            Toast.makeText(context, R.string.scene_failed, Toast.LENGTH_SHORT).show();
        });
    }
}
