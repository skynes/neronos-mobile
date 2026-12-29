package net.skynes.neronos;

import android.content.Context;
import android.content.res.Configuration;
import java.util.Locale;
import java.util.regex.Pattern;

final class ReplyLanguage {
    private static final Pattern RUSSIAN = Pattern.compile("[А-Яа-яЁё]");
    private static final Pattern ENGLISH = Pattern.compile("[A-Za-z]{2,}");

    static boolean russian(String text) {
        if (RUSSIAN.matcher(text).find()) return true;
        if (ENGLISH.matcher(text).find()) return false;
        return Locale.getDefault().getLanguage().equals("ru");
    }

    static String instruction(String text) {
        return russian(text) ? " Отвечай по-русски. Не переводи идентификаторы команд."
                : " Use the language of the user's request, not the tools or system instructions.";
    }

    static Context context(Context app, String text) {
        Configuration config = new Configuration(app.getResources().getConfiguration());
        config.setLocale(russian(text) ? Locale.forLanguageTag("ru") : Locale.ENGLISH);
        return app.createConfigurationContext(config);
    }
}
