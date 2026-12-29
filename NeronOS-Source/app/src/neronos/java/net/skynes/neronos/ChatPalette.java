package net.skynes.neronos;

import android.content.Context;
import android.content.res.Configuration;
import android.util.TypedValue;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.ColorUtils;

import com.f2p.neron.R;

final class ChatPalette {
    final int accent, onAccent, text, muted, background, surface, bubble;

    static int theme(Context context) {
        int mode = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        boolean light = context.getSharedPreferences(HomeActivity.class.getSimpleName(), Context.MODE_PRIVATE)
                .getBoolean("light_home", mode == Configuration.UI_MODE_NIGHT_NO);
        return light ? R.style.NeronChatLight : R.style.NeronChatDark;
    }

    static void apply(AppCompatActivity activity, boolean overlay) {
        activity.setTheme(theme(activity));
        if (overlay) activity.getTheme().applyStyle(R.style.NeronChatOverlay, true);
    }

    ChatPalette(Context context) {
        accent = color(context, android.R.attr.colorAccent);
        onAccent = color(context, R.attr.chatOnAccent);
        text = color(context, R.attr.homeInk);
        muted = color(context, R.attr.homeMuted);
        background = color(context, R.attr.homeBackdrop);
        surface = ColorUtils.blendARGB(background, accent, .065f);
        bubble = ColorUtils.blendARGB(background, accent, .17f);
    }

    private static int color(Context context, int attr) {
        TypedValue value = new TypedValue();
        context.getTheme().resolveAttribute(attr, value, true);
        return value.data;
    }
}
