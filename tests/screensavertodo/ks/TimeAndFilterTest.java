// SPDX-License-Identifier: Apache-2.0
package screensavertodo.ks;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.stream.Collectors;

/** Deterministic JVM regressions; callable from the suite or as a standalone main. */
public final class TimeAndFilterTest {
    private static final ZoneId AMSTERDAM = ZoneId.of("Europe/Amsterdam");
    private static final String CALENDAR = "calendar.test";
    private static int assertions;

    private static void check(boolean ok, String label) {
        assertions++;
        if (!ok) throw new AssertionError(label);
    }

    private static ZonedDateTime clock(String text) {
        return ZonedDateTime.parse(text + "[Europe/Amsterdam]");
    }

    private static TodoPlugin.Task task(String title, String due) {
        return new TodoPlugin.Task(title, "", due, Map.of());
    }

    private static AgendaEvent event(String title, String start, String end) {
        AgendaEvent result = AgendaEvent.parse(Map.of("summary", title, "start", start, "end", end), AMSTERDAM, CALENDAR);
        check(result != null, "valid calendar fixture " + title);
        return result;
    }

    private static CombinedRows combined(List<TodoPlugin.Task> tasks, List<AgendaEvent> events, int maxTasks) {
        Map<String, Object> calendar = Map.of("calendar", CALENDAR);
        return new CombinedRows(tasks, events, Map.of(CALENDAR, calendar), new TodoDisplay(Map.of(
            "calendars", List.of(calendar), "clock", "24-hour", "maxTasks", maxTasks,
            "maxEvents", 10, "days", 3, "agendaDays", 3), null));
    }

    private static List<String> titles(List<TodoPlugin.Task> rows) {
        return rows.stream().map(row -> row.title).collect(Collectors.toList());
    }

    private static void relative(TodoPlugin.Task task, ZonedDateTime now, String expected) {
        String actual = TodoCard.relative(task, now, new CardStrings());
        check(expected.equals(actual), task.title + ": expected " + expected + ", got " + actual);
    }

    private static void testCountdowns() {
        ZonedDateTime spring = clock("2026-03-29T01:30:00+01:00");
        TodoPlugin.Task springDue = task("spring offset", "2026-03-29T03:30:00+02:00");
        relative(springDue, spring, "In 1 h");
        relative(task("spring local", "2026-03-29T03:30:00"), spring, "In 1 h");
        relative(springDue, clock("2026-03-29T03:00:00+02:00"), "In 30 min");
        relative(springDue, clock("2026-03-29T03:30:00+02:00"), "Now");
        relative(springDue, clock("2026-03-29T03:30:01+02:00"), "Overdue");

        // The later repeated hour can have a smaller wall-clock time but still be in the future.
        TodoPlugin.Task secondHour = task("fall future", "2026-10-25T02:15:00+01:00");
        relative(secondHour, clock("2026-10-25T02:45:00+02:00"), "In 30 min");
        relative(secondHour, clock("2026-10-25T02:00:00+02:00"), "In 1 h");
        relative(task("fall past", "2026-10-25T02:45:00+02:00"),
            clock("2026-10-25T02:15:00+01:00"), "Overdue");
        relative(task("fall same offset", "2026-10-25T02:45:00+01:00"),
            clock("2026-10-25T02:15:00+01:00"), "In 30 min");
        relative(task("fall local earlier offset", "2026-10-25T02:45:00"),
            clock("2026-10-25T02:15:00+01:00"), "Overdue");
    }

    private static void testOrderingAndLimits() {
        ZonedDateTime now = clock("2026-10-25T00:00:00+02:00");
        TodoPlugin.Task later = task("Later", "2026-10-25T02:15:00+01:00");
        TodoPlugin.Task earlier = task("Earlier", "2026-10-25T02:45:00+02:00");
        List<TodoPlugin.Task> reversed = List.of(later, earlier);
        check(titles(TodoPlugin.visible(reversed, now, 1, 1, false)).equals(List.of("Earlier")),
            "instant order must precede maxTasks truncation");
        check(titles(TodoPlugin.visible(reversed, now.toLocalDate(), 1, 1, false)).equals(List.of("Earlier")),
            "legacy date API also limits by instant");
        check(titles(combined(reversed, List.of(), 1).at(now)).equals(List.of("Earlier")),
            "combined task limit keeps earliest instant");

        AgendaEvent earlierEvent = event("Earlier event", "2026-10-25T02:45:00+02:00", "2026-10-25T02:55:00+02:00");
        AgendaEvent laterEvent = event("Later event", "2026-10-25T02:15:00+01:00", "2026-10-25T02:30:00+01:00");
        check(titles(combined(List.of(later), List.of(earlierEvent), 10).at(now))
            .equals(List.of("Earlier event", "Later")), "calendar before task across fold");
        check(titles(combined(List.of(earlier), List.of(laterEvent), 10).at(now))
            .equals(List.of("Earlier", "Later event")), "task before calendar across fold");
        List<TodoPlugin.Task> calendarOnly = combined(List.of(), List.of(laterEvent, earlierEvent), 10).at(now);
        check(titles(calendarOnly).equals(List.of("Earlier event", "Later event")), "calendar instant order survives merge");
        check(calendarOnly.get(0).event.start.equals(earlierEvent.start)
            && calendarOnly.get(0).instant.equals(earlierEvent.start), "Agenda.Item and Task retain event instant");
        check(calendarOnly.get(0).event.time.equals("02:45 - 02:55"), "event clock remains local");

        AgendaEvent allDay = event("All day", "2026-10-25", "2026-10-26");
        TodoPlugin.Task dateOnly = task("Date only", "2026-10-25");
        List<TodoPlugin.Task> rows = combined(List.of(later, dateOnly, earlier), List.of(allDay), 10).at(now);
        check(titles(rows).equals(List.of("Date only", "All day", "Earlier", "Later")),
            "date-only and all-day lead timed rows on their date");
        check(rows.get(0).instant == null && rows.get(1).instant == null, "date-only/all-day have no instant");
        check(combined(List.of(), List.of(allDay), 10).at(clock("2026-10-26T00:00:00+01:00")).isEmpty(),
            "all-day exclusive end still respected");
        check(TodoPlugin.visible(List.of(dateOnly, earlier), now, 1, 1, false).get(0) == dateOnly,
            "date-only priority applies before task limit");
        TodoPlugin.Task undated = task("Undated", "");
        check(TodoPlugin.visible(List.of(later, undated), now, 1, 1, true).get(0) == undated, "undated first preserved");
        check(TodoPlugin.visible(List.of(undated, earlier), now, 1, 1, false).get(0) == earlier, "undated last preserved");
    }

    private static void testDatesZonesAndFallbacks() {
        ZonedDateTime now = clock("2026-03-29T12:00:00+02:00");
        TodoPlugin.Task today = task("today date", "2026-03-29");
        check(today.instant == null && today.time == null, "date-only is not converted into midnight deadline");
        relative(today, now, "Today");
        relative(task("past date", "2026-03-28"), now, "Overdue");
        relative(task("tomorrow date", "2026-03-30"), now, "Tomorrow");
        relative(task("later date", "2026-03-31"), now, "In 2 days");
        relative(task("tomorrow timed", "2026-03-30T00:30:00+02:00"), now, "Tomorrow");
        check(task("invalid", "not-a-date").date == null, "invalid deadline remains undated");
        check(task("undated", "").instant == null, "empty deadline remains undated");

        TodoPlugin.Task local = task("local fallback", "2026-12-01T13:00:00");
        check(local.instant.equals(Instant.parse("2026-12-01T12:00:00Z")), "bare local deadline uses system zone");
        TodoPlugin.Task gap = task("local gap", "2026-03-29T02:30:00");
        check(gap.instant.equals(LocalDateTime.parse("2026-03-29T02:30:00").atZone(AMSTERDAM).toInstant())
            && gap.time.equals(LocalTime.of(3, 30)), "nonexistent local deadline follows zone gap resolution");
        check(task("local fold", "2026-10-25T02:15:00").instant.equals(Instant.parse("2026-10-25T00:15:00Z")),
            "ambiguous bare local deadline uses Java's earlier offset");
        AgendaEvent localEvent = event("local event", "2026-12-01T13:00:00", "2026-12-01T14:00:00");
        check(localEvent.start.equals(local.instant), "calendar and todo agree on local fallback");

        TodoPlugin.Task utc = task("UTC", "2026-03-28T23:30:00Z");
        check(utc.date.equals(LocalDate.parse("2026-03-29")) && utc.time.equals(LocalTime.of(0, 30)),
            "UTC deadline groups by kiosk date");
        AgendaEvent utcEvent = event("UTC event", "2026-03-28T23:45:00Z", "2026-03-29T00:00:00Z");
        CombinedRows rows = combined(List.of(utc, today), List.of(utcEvent), 10);
        List<TodoPlugin.Task> amsterdamRows = rows.at(clock("2026-03-29T00:00:00+01:00"));
        check(titles(amsterdamRows).equals(List.of("today date", "UTC", "UTC event")), "UTC calendar/todo grouped on local date");
        ZonedDateTime utcNow = ZonedDateTime.parse("2026-03-28T23:00:00Z");
        List<TodoPlugin.Task> utcRows = rows.at(utcNow);
        check(titles(utcRows).equals(List.of("UTC", "UTC event", "today date")), "zone change regroups timed rows, not date-only rows");
        check(utcRows.get(0).date.equals(LocalDate.parse("2026-03-28"))
            && utcRows.get(0).time.equals(LocalTime.of(23, 30)) && utcRows.get(0).instant.equals(utc.instant),
            "todo presentation zone changes without losing instant");
        check(utcRows.get(1).event.time.equals("23:45 - 00:00"), "calendar presentation zone is recalculated");
        relative(utc, utcNow, "In 30 min");
        // Filtering must use the current display date, not the cached parsing zone's date.
        TodoPlugin.Task boundary = task("Boundary", "2026-03-29T23:30:00Z");
        check(TodoPlugin.visible(List.of(boundary), clock("2026-03-29T12:00:00+02:00"), 1, 10, false).isEmpty(),
            "local next-day boundary excluded");
        check(TodoPlugin.visible(List.of(boundary), ZonedDateTime.parse("2026-03-29T12:00:00Z"), 1, 10, false).size() == 1,
            "zone reprojection occurs before day-window filtering");
    }

    private static void testUnicodeFilters() {
        LocalDate date = LocalDate.parse("2026-10-25");
        for (String mode : List.of("Prefix", "Suffix", "Contains")) {
            for (boolean decomposedTitle : List.of(false, true)) {
                String marker = decomposedTitle ? "Prive\u0301:" : "Privé:";
                String ruleMarker = decomposedTitle ? "PRIVÉ:" : "PRIVE\u0301:";
                String title = mode.equals("Prefix") ? marker + " hidden" : mode.equals("Suffix") ? "hidden " + marker : "hidden " + marker + " hidden";
                Map<String, Object> filter = Map.of("filters", List.of(Map.of("mode", mode, "text", ruleMarker)));
                TodoPlugin.Task hidden = new TodoPlugin.Task(title, "", "2026-10-25", filter);
                TodoPlugin.Task publicTask = new TodoPlugin.Task("Public", "", "2026-10-25", filter);
                check(titles(TodoPlugin.visible(List.of(hidden, publicTask), date, 1, 1, false)).equals(List.of("Public")),
                    "NFC todo " + mode + " in both normalization directions before limit");
                Map<String, Object> calendar = Map.of("calendar", CALENDAR, "filters", filter.get("filters"));
                check(AgendaSettings.parse(Map.of("calendars", List.of(calendar))).calendars.get(CALENDAR).hides(title),
                    "same NFC calendar " + mode);
            }
        }
        Map<String, Object> emoji = Map.of("filters", List.of(Map.of("mode", "Contains", "text", "  PRIVÉ:\u00a0 🛒\ufe0f NOTE  ")));
        TodoPlugin.Task hidden = new TodoPlugin.Task("Prive\u0301:\t🛒\nNote", "", "2026-10-25", emoji);
        check(TodoPlugin.visible(List.of(hidden), date, 1, 10, false).isEmpty(), "NFC preserves whitespace/emoji-selector normalization");
        TodoPlugin.Task accentDistinct = new TodoPlugin.Task("Prive: public", "", "2026-10-25",
            Map.of("filters", List.of(Map.of("mode", "Prefix", "text", "Privé:"))));
        check(TodoPlugin.visible(List.of(accentDistinct), date, 1, 10, false).size() == 1,
            "NFC does not erase semantically distinct accents");
    }

    @SuppressWarnings("unchecked")
    private static void testBatchComparison() throws ReflectiveOperationException {
        Class<?> type = Class.forName("screensavertodo.ks.TodoPlugin$Batch");
        Constructor<?> constructor = type.getDeclaredConstructor(int.class, Map.class, Map.class, ZonedDateTime.class);
        constructor.setAccessible(true);
        ZonedDateTime now = clock("2026-10-25T00:00:00+02:00");
        Object a = constructor.newInstance(1, Map.of(), Map.of(), now);
        Object b = constructor.newInstance(1, Map.of(), Map.of(), now);
        Field tasks = type.getDeclaredField("tasks");
        tasks.setAccessible(true);
        List<TodoPlugin.Task> left = (List<TodoPlugin.Task>) tasks.get(a);
        List<TodoPlugin.Task> right = (List<TodoPlugin.Task>) tasks.get(b);
        left.add(task("same wall time", "2026-10-25T02:30:00+02:00"));
        right.add(task("same wall time", "2026-10-25T02:30:00+01:00"));
        check(left.get(0).date.equals(right.get(0).date) && left.get(0).time.equals(right.get(0).time), "fold comparison fixture has same wall time");
        Method same = type.getDeclaredMethod("sameContent", type);
        same.setAccessible(true);
        check(!((Boolean) same.invoke(a, b)), "batch must notice offset-only deadline changes");
        right.clear();
        right.add(task("same wall time", "2026-10-25T00:30:00Z"));
        check((Boolean) same.invoke(a, b), "equivalent offset formats remain equal content");
    }

    public static void run() throws ReflectiveOperationException {
        TimeZone previous = TimeZone.getDefault();
        assertions = 0;
        try {
            TimeZone.setDefault(TimeZone.getTimeZone(AMSTERDAM));
            testCountdowns();
            testOrderingAndLimits();
            testDatesZonesAndFallbacks();
            testUnicodeFilters();
            testBatchComparison();
        } finally {
            TimeZone.setDefault(previous);
        }
        System.out.println("TimeAndFilterTest passed (" + assertions + " assertions)");
    }

    public static void main(String[] args) throws ReflectiveOperationException { run(); }
}
