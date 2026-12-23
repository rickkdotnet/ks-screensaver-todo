// SPDX-License-Identifier: Apache-2.0
package screensavertodo.ks;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class CombinedRows {
    private final List<TodoPlugin.Task> tasks;
    private final List<AgendaEvent> events = new ArrayList<>();
    private final Map<String, Map<?, ?>> styles;
    private final TodoDisplay display;
    private final AgendaSettings agenda;

    CombinedRows(List<TodoPlugin.Task> tasks, List<AgendaEvent> events, Map<String, Map<?, ?>> styles, TodoDisplay display) {
        this.tasks = tasks;
        this.styles = styles;
        this.display = display;
        Map<String, Object> values = new LinkedHashMap<>(display.values);
        values.put("days", display.number("agendaDays", 3, 1, 7));
        agenda = AgendaSettings.parse(values);
        for (AgendaEvent event : events) {
            AgendaSettings.Style style = agenda.calendars.get(event.calendar);
            if (style != null && !style.hides(event.summary)) this.events.add(event);
        }
    }

    List<TodoPlugin.Task> at(ZonedDateTime now) {
        boolean undatedFirst = display.undatedFirst();
        List<TodoPlugin.Task> rows = TodoPlugin.visible(tasks, now.toLocalDate(), display.number("days", 3, 1, 7),
            display.number("maxTasks", 5, 1, 10), undatedFirst);
        for (Agenda.Day day : Agenda.days(events, now, agenda)) {
            for (Agenda.Item event : day.items) rows.add(new TodoPlugin.Task(event, day.date, styles.get(event.calendar)));
        }
        Comparator<LocalDate> dates = undatedFirst ? Comparator.nullsFirst(LocalDate::compareTo) : Comparator.nullsLast(LocalDate::compareTo);
        rows.sort(Comparator.comparing((TodoPlugin.Task row) -> row.date, dates)
            .thenComparing(row -> row.time, Comparator.nullsFirst(LocalTime::compareTo)));
        return rows;
    }
}