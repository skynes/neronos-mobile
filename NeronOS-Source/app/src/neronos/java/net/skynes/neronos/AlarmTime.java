package net.skynes.neronos;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Wall-clock input becomes one explicit instant before the user approves it. */
record AlarmTime(LocalTime time, Day day) {
    enum Day { NEXT, TODAY, TOMORROW }
    private static final Pattern DIGITAL = Pattern.compile("([01]?[0-9]|2[0-3]):([0-5][0-9])");
    private static final Pattern REQUEST = Pattern.compile(
            "(?:поставь |установи )?будильник (?:на )?(?:(сегодня|завтра) (?:на |в )?)?(.+?)(?: (сегодня|завтра))?");
    private static final List<String> SMALL = List.of("ноль", "один", "два", "три", "четыре", "пять",
            "шесть", "семь", "восемь", "девять", "десять", "одиннадцать", "двенадцать",
            "тринадцать", "четырнадцать", "пятнадцать", "шестнадцать", "семнадцать",
            "восемнадцать", "девятнадцать");
    private static final List<String> TENS = List.of("двадцать", "тридцать", "сорок", "пятьдесят");

    static AlarmTime parse(String normalized) {
        Matcher request = REQUEST.matcher(normalized);
        if (!request.matches() || (request.group(1) != null && request.group(3) != null)) return null;
        String when = request.group(1) != null ? request.group(1) : request.group(3);
        Day day = "завтра".equals(when) ? Day.TOMORROW : "сегодня".equals(when) ? Day.TODAY : Day.NEXT;
        String raw = request.group(2);
        Matcher time = DIGITAL.matcher(raw);
        if (time.matches()) return new AlarmTime(LocalTime.of(Integer.parseInt(time.group(1)),
                Integer.parseInt(time.group(2))), day);
        // Require an unambiguous spoken time. "двадцать три" means 23:00, not 20:03.
        for (int hour = 23; hour >= 0; hour--) {
            String prefix = words(hour);
            if (raw.equals(prefix)) return new AlarmTime(LocalTime.of(hour, 0), day);
            if (!raw.startsWith(prefix + " ")) continue;
            String suffix = raw.substring(prefix.length() + 1);
            for (int minute = 0; minute <= 59; minute++) {
                String spoken = minute < 10 ? "ноль " + words(minute) : words(minute);
                if (spoken.equals(suffix)) return new AlarmTime(LocalTime.of(hour, minute), day);
            }
        }
        return null;
    }

    private static String words(int value) {
        if (value < 20) return SMALL.get(value);
        return TENS.get(value / 10 - 2) + (value % 10 == 0 ? "" : " " + SMALL.get(value % 10));
    }

    static void addGrammar(List<String> phrases) {
        phrases.add("поставь будильник на завтра в семь тридцать");
        phrases.add("поставь будильник на семь тридцать завтра");
        phrases.add("установи будильник сегодня на двадцать три ноль пять");
        for (String number : SMALL) phrases.add("будильник на " + number);
        for (String number : TENS) phrases.add("будильник на семь " + number);
    }

    LocalDate dateAt(ZonedDateTime now) {
        boolean nextDay = day == Day.TOMORROW || (day == Day.NEXT && !time.isAfter(now.toLocalTime()));
        return now.toLocalDate().plusDays(nextDay ? 1 : 0);
    }

    /** Never silently shift a nonexistent local time or choose one of two clock offsets. */
    static ZonedDateTime resolve(LocalDate date, LocalTime time, ZoneId zone) {
        LocalDateTime local = date.atTime(time);
        var offsets = zone.getRules().getValidOffsets(local);
        return offsets.size() == 1 ? ZonedDateTime.ofStrict(local, offsets.get(0), zone) : null;
    }

    static boolean stillValid(ZonedDateTime preview, ZonedDateTime now) {
        return preview != null && preview.getZone().equals(now.getZone()) && preview.isAfter(now)
                && preview.equals(resolve(preview.toLocalDate(), preview.toLocalTime(), now.getZone()));
    }
}
