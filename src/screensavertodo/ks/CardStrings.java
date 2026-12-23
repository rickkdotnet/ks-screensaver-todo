package screensavertodo.ks;

import java.util.Locale;

final class CardStrings {
    static final Locale LOCALE = Locale.ENGLISH;
    String weekday(java.time.LocalDate day) {
        String full = day.getDayOfWeek().getDisplayName(java.time.format.TextStyle.FULL, LOCALE);
        return full.substring(0, full.offsetByCodePoints(0, Math.min(3, full.codePointCount(0, full.length()))));
    }
    String month(java.time.LocalDate day) {
        String shortName = day.format(java.time.format.DateTimeFormatter.ofPattern("MMM", LOCALE));
        return shortName.endsWith(".") ? shortName.substring(0, shortName.length() - 1) : shortName;
    }
    String today() { return "Today"; }
    String tomorrow() { return "Tomorrow"; }
    String now() { return "Now"; }
    String overdue() { return "Overdue"; }
    String days(long n) { return "In " + n + " days"; }
    String minutes(long n) { return "In " + n + " min"; }
    String hours(long n) { return "In " + n + " h"; }
    static java.time.format.DateTimeFormatter clock(boolean clock24) {
        return java.time.format.DateTimeFormatter.ofPattern(clock24 ? "HH:mm" : "h:mm a", LOCALE);
    }
}