// SPDX-License-Identifier: Apache-2.0
package screensavertodo.ks;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import me.jxl.kiosk.plugins.KioskPlugin;
import me.jxl.kiosk.plugins.PluginHost;

public final class TodoPlugin implements KioskPlugin {
    private static final String KEY = "todo_preview";
    private static final String SAVER = "screensaver.state";
    private static final String HA_ENTITY = "ha.entity.";
    private String visibilitySwitch = "";
    private boolean visibilityAllowed = true;
    private PluginHost host;
    private Map<String, Object> settings;
    private final Map<String, Map<?, ?>> lists = new LinkedHashMap<>();
    private boolean active, preview, blocked, busy;
    private int revision, saverRevision;
    private static final String HA = "ks.ha.subscription.";
    private final Map<String, String> subscriptions = new LinkedHashMap<>();
    private final Map<String, String> liveErrors = new LinkedHashMap<>();
    private boolean refreshPending;
    private int pushes, calendarPushes, calendarGeneration;
    private java.time.ZonedDateTime calendarWindow;
    private final java.util.Set<String> calendarSnapshots = new java.util.HashSet<>();

    @Override public synchronized void start(PluginHost h, Map<String, Object> values) {
        host = h;
        configure(values);
        h.subscribe(SAVER);
        h.subscribe("screensaver.appearance");
        final int seen = saverRevision;
        h.executeCommand("isScreensaverActive", Collections.emptyMap(), (ok, data, error) -> { synchronized (this) {
            if (host == h && seen == saverRevision && ok && data instanceof Boolean) setActive((Boolean) data);
        }});
        h.executeCommand("getScreensaverAppearance", Collections.emptyMap(), (ok, data, error) -> { synchronized (this) {
            if (host == h && appearanceRevision == 0 && ok && data instanceof Map) appearance((Map<?, ?>) data);
        }});
    }

    @Override public synchronized void configure(Map<String, Object> values) {
        settings = new LinkedHashMap<>(values);
        lists.clear();
        Object rows = values.get("lists");
        if (rows instanceof List && !((List<?>) rows).isEmpty()) {
            for (Object row : (List<?>) rows) {
                String id = string(field(row, "entity"), "");
                if (lists.size() < 6 && row instanceof Map) lists.putIfAbsent(id, (Map<?, ?>) row);
            }
        }
        Object calendars = values.get("calendars");
        if (calendars instanceof List) {
            int count = 0;
            for (Object row : (List<?>) calendars) {
                if (count++ >= 6) break;
                if (row instanceof Map) lists.putIfAbsent(string(field(row, "calendar"), ""), (Map<?, ?>) row);
            }
        }
        String oldSwitch = visibilitySwitch;
        visibilitySwitch = string(values.get("visibilitySwitch"), "").trim();
        if (!oldSwitch.equals(visibilitySwitch)) {
            visibilityAllowed = visibilitySwitch.isEmpty();
            if (validSwitch(oldSwitch)) host.unsubscribe(HA_ENTITY + oldSwitch);
            if (validSwitch(visibilitySwitch)) host.subscribe(HA_ENTITY + visibilitySwitch);
        }
        restart();
    }

    private static boolean validSwitch(String id) {
        return id.length() <= 255 && id.matches("(switch|input_boolean)[.][a-z0-9_]+");
    }

    @Override public synchronized void execute(String command, Map<String, Object> args) {
        if ("hide".equals(command)) {
            if (!preview) return;
            preview = false;
        } else if ("preview".equals(command)) preview = true;
        else return;
        restart();
    }

    private int appearanceRevision;
    private int[] night;
    private Batch displayed, shown;
    private Tap shownTap;
    private String shownEmpty, shownWarning;
    private int[] shownNight;

    private void appearance(Map<?, ?> data) {
        boolean was = eligible();
        // Now Playing is reported for both the full-screen and shared layouts.
        boolean playerCoversSaver = Boolean.TRUE.equals(data.get("nowPlaying"))
            && !Boolean.TRUE.equals(data.get("nowPlayingShared"));
        blocked = Boolean.TRUE.equals(data.get("widgetsHidden")) || "blank".equals(data.get("view"))
            || playerCoversSaver;
        Object ink = data.get("textColor"), glass = data.get("cardColor");
        if (!(glass instanceof Number)) glass = data.get("backgroundColor");
        int[] next = Boolean.TRUE.equals(data.get("night")) && ink instanceof Number
            ? new int[] {(int) ((Number) ink).longValue(), glass instanceof Number ? (int) ((Number) glass).longValue() : 0xFF000000}
            : null;
        boolean recolor = !java.util.Arrays.equals(night, next);
        night = next;
        if (was != eligible()) restart();
        else if (recolor && eligible() && displayed != null) render(displayed);
    }

    @Override public synchronized void onEvent(String event, Map<String, Object> payload) {
        if (("ks." + SAVER).equals(event) && payload.get("active") instanceof Boolean) {
            saverRevision++;
            setActive((Boolean) payload.get("active"));
        } else if ("ks.screensaver.appearance".equals(event)) {
            appearanceRevision++;
            appearance(payload);
        } else if (validSwitch(visibilitySwitch) && ("ks." + HA_ENTITY + visibilitySwitch).equals(event)) {
            boolean was = eligible();
            visibilityAllowed = "available".equals(payload.get("status")) && "on".equals(payload.get("state"));
            if (was != eligible()) restart();
        } else if (event.startsWith(HA)) {
            String key = event.substring(HA.length());
            String id = subscriptions.get(key);
            if (id == null || !eligible()) return;
            Object type = payload.get("type");
            if ("ended".equals(type)) {
                subscriptions.remove(key);
                liveFailure(id, "subscription ended: " + payload.get("error"));
            } else if ("disconnected".equals(type)) {
                liveFailure(id, "disconnected, waiting to reconnect");
            } else if ("event".equals(type) || "resubscribed".equals(type)
                    || "overflow".equals(type) || "too_large".equals(type)) {
                if ("event".equals(type) && key.startsWith("calendar.watch.")) {
                    if (field(payload.get("event"), "events") instanceof List) {
                        if (!calendarSnapshots.add(key)) calendarPushes++;
                    } else {
                        liveFailure(id, "unexpected calendar snapshot; fetching via get_events");
                        refreshPending = true;
                        launch();
                        return;
                    }
                } else if ("event".equals(type) && key.startsWith("todo.")) pushes++;
                liveErrors.remove(id);
                refreshPending = true;
                launch();
            }
        }
    }

    private void setActive(boolean value) {
        if (active == value) return;
        active = value;
        if (!preview) restart();
    }

    private boolean eligible() { return visibilityAllowed && (preview || active && !blocked); }

    @Override public synchronized void stop() {
        cancelPoll();
        if (requests != null) requests.clear();
        revision++;
        saverRevision++;
        // KS revokes the host and removes its subscriptions and overlay before stop().
        host = null;
        visibilitySwitch = "";
        visibilityAllowed = true;
        subscriptions.clear();
        liveErrors.clear();
        refreshPending = false;
        active = preview = blocked = busy = false;
        appearanceRevision = 0;
        night = null;
        displayed = shown = null;
        shownTap = null;
    }

    private void restart() {
        shownTap = null;
        cancelPoll();
        revision++;
        stopFollowing();
        refreshPending = false;
        pushes = calendarPushes = 0;
        calendarWindow = null;
        calendarSnapshots.clear();
        displayed = null;
        liveErrors.clear();
        if (shown != null) {
            shown = null;
            host.hideOverlay(KEY);
        }
        if (eligible()) {
            refreshPending = true;
            launch();
            follow();
            schedulePoll();
        }
        else if (!visibilityAllowed) reportStatus(validSwitch(visibilitySwitch)
            ? "Hidden until the Home Assistant visibility switch is on."
            : "Choose a switch or input boolean for visibility.", !validSwitch(visibilitySwitch));
        else if (active && blocked) reportStatus("Hidden by the current screensaver layout or widget policy.", false);
        else reportStatus("Ready. Waiting for the screensaver or Show preview.", false);
    }

    private void reportStatus(String message, boolean error) {
        // Diagnostic build: isolate host status snapshots from overlay changes.
        if (sendStatus) host.status(message, error);
    }

    private void stopFollowing() {
        List<String> keys = new ArrayList<>(subscriptions.keySet());
        subscriptions.clear();
        for (String key : keys) host.haUnsubscribe(key);
    }

    private void follow() {
        int index = 0;
        for (String id : lists.keySet()) {
            if (!id.matches("todo[.][a-z0-9_]+")) continue;
            String key = "todo." + revision + "." + index++;
            Map<String, Object> message = new LinkedHashMap<>();
            message.put("type", "todo/item/subscribe");
            message.put("entity_id", id);
            subscriptions.put(key, id);
            try {
                subscribe(key, message, (ok, data, error) -> { synchronized (this) {
                    if (!ok && subscriptions.remove(key) != null) liveFailure(id, error);
                }});
            } catch (RuntimeException ex) {
                subscriptions.remove(key);
                liveFailure(id, ex.getMessage());
            }
        }
    }

    static Map<String, Object> calendarSubscription(String id, java.time.ZonedDateTime from, java.time.ZonedDateTime until) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("type", "calendar/event/subscribe");
        message.put("entity_id", id);
        message.put("start", java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(from));
        message.put("end", java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(until));
        return message;
    }

    private void renewCalendarWatches(Batch batch) {
        if (batch.from.equals(calendarWindow)) return;
        calendarWindow = batch.from;
        for (String key : new ArrayList<>(subscriptions.keySet())) {
            if (!key.startsWith("calendar.watch.")) continue;
            subscriptions.remove(key);
            host.haUnsubscribe(key);
        }
        calendarSnapshots.clear();
        int generation = ++calendarGeneration, index = 0;
        for (String id : lists.keySet()) {
            if (!id.matches("calendar[.][a-z0-9_]+")) continue;
            String key = "calendar.watch." + generation + "." + index++;
            subscriptions.put(key, id);
            try {
                subscribe(key, calendarSubscription(id, batch.from, batch.until), (ok, data, error) -> { synchronized (this) {
                    if (!ok && subscriptions.remove(key) != null) liveFailure(id, error);
                }});
            } catch (RuntimeException ex) {
                subscriptions.remove(key);
                liveFailure(id, ex.getMessage());
            }
        }
    }

    interface PollTimer { void schedule(Runnable task, long delay); void cancel(Runnable task); }
    private static PollTimer androidTimer() {
        return new PollTimer() {
            private android.os.Handler handler;
            public void schedule(Runnable task, long delay) {
                if (handler == null) handler = new android.os.Handler(android.os.Looper.getMainLooper());
                handler.postDelayed(task, delay);
            }
            public void cancel(Runnable task) { if (handler != null) handler.removeCallbacks(task); }
        };
    }
    private final PollTimer timer;
    private Runnable poll;
    private final boolean sendStatus;
    private final HaRequests requests;
    public TodoPlugin() { this(androidTimer(), false, true); }
    TodoPlugin(PollTimer timer) { this(timer, true, false); }
    TodoPlugin(PollTimer timer, boolean sendStatus, boolean paceRequests) {
        this.timer = timer;
        this.sendStatus = sendStatus;
        requests = paceRequests ? new HaRequests(timer, this) : null;
    }
    private void request(java.util.function.Consumer<Runnable> send) {
        if (requests == null) send.accept(() -> {});
        else requests.submit(send);
    }

    private void subscribe(String key, Map<String, Object> message, PluginHost.CommandCallback callback) {
        PluginHost session = host;
        request(done -> {
            if (host != session || !subscriptions.containsKey(key)) { done.run(); return; }
            try {
                session.haSubscribe(key, message, (ok, data, error) -> { synchronized (this) {
                    done.run();
                    if (host == session) callback.onResult(ok, data, error);
                }});
            } catch (RuntimeException ex) {
                done.run();
                callback.onResult(false, null, ex.getMessage());
            }
        });
    }

    private void cancelPoll() {
        if (poll != null) timer.cancel(poll);
        poll = null;
    }
    private void schedulePoll() {
        if (poll != null || !eligible()) return;
        boolean needsPoll = lists.keySet().stream().anyMatch(id -> id.startsWith("calendar.")
            || id.matches("todo[.][a-z0-9_]+") && !subscriptions.containsValue(id));
        if (!needsPoll) return;
        int current = revision;
        poll = () -> {
            synchronized (this) {
                if (host == null || revision != current || !eligible()) return;
                poll = null;
                refreshPending = true;
                launch();
                schedulePoll();
            }
        };
        timer.schedule(poll, 60_000);
    }

    private void liveFailure(String id, String error) {
        liveErrors.put(id, error);
        schedulePoll();
        reportStatus(liveStatus(), true);
    }

    private String liveStatus() {
        String status = "To-do updates: " + pushes + " · Calendar snapshots: " + calendarSnapshots.size()
            + " · Calendar updates: " + calendarPushes + (poll == null ? "" : " · Poll: 60s");
        return liveErrors.isEmpty() ? status : status + " · " + liveErrors;
    }

    // Coalesce events while a batch is running; keep the existing card during a live refresh.
    private void launch() {
        if (busy || !eligible() || !refreshPending) return;
        refreshPending = false;
        read(new Batch(revision, lists, settings), 0);
    }

    private static final class Batch {
        final int revision;
        final Map<String, Map<?, ?>> lists;
        final List<String> ids;
        final List<Task> tasks = new ArrayList<>();
        final List<String> failed = new ArrayList<>();
        final List<AgendaEvent> events = new ArrayList<>();
        final Map<String, List<Task>> todoResults = new LinkedHashMap<>();
        final Map<String, List<AgendaEvent>> calendarResults = new LinkedHashMap<>();
        final java.time.ZonedDateTime from, until;
        Batch(int revision, Map<String, Map<?, ?>> lists, Map<String, Object> settings) {
            java.time.ZoneId zone = java.time.ZoneId.systemDefault();
            java.time.LocalDate today = java.time.LocalDate.now(zone);
            from = today.atStartOfDay(zone);
            until = today.plusDays(number(settings.get("agendaDays"), 3, 1, 7)).atStartOfDay(zone);
            this.revision = revision;
            this.lists = new LinkedHashMap<>(lists);
            this.ids = new ArrayList<>(lists.keySet());
        }
        boolean sameContent(Batch other) {
            if (!events.equals(other.events) || tasks.size() != other.tasks.size()) return false;
            for (int i = 0; i < tasks.size(); i++) {
                Task a = tasks.get(i), b = other.tasks.get(i);
                if (!a.title.equals(b.title) || !a.description.equals(b.description) || !a.style.equals(b.style)
                        || !java.util.Objects.equals(a.date, b.date) || !java.util.Objects.equals(a.time, b.time)) return false;
            }
            return true;
        }
    }

    private void read(Batch batch, int index) {
        if (index >= batch.ids.size()) {
            render(batch);
            renewCalendarWatches(batch);
            launch();
            return;
        }
        String id = batch.ids.get(index);
        boolean calendar = id.matches("calendar[.][a-z0-9_]+");
        if (!calendar && !id.matches("todo[.][a-z0-9_]+")) {
            batch.failed.add(id.isEmpty() ? "no entity selected" : id + " is not a supported entity");
            read(batch, index + 1);
            return;
        }
        PluginHost session = host;
        busy = true;
        request(done -> {
            if (host != session || batch.revision != revision) {
                done.run();
                if (host == session) { busy = false; launch(); }
                return;
            }
            try {
                session.haCall(calendar ? calendarMessage(id, batch.from, batch.until) : message(id), (ok, data, error) -> { synchronized (this) {
                    done.run();
                    if (host != session) return;
                    busy = false;
                    if (batch.revision != revision) { launch(); return; }
                    if (calendar) {
                        List<AgendaEvent> parsed = ok ? events(data, id, batch.from.getZone()) : null;
                        if (parsed == null) keepLast(batch, id, ok ? "unexpected response" : error);
                        else { batch.calendarResults.put(id, parsed); batch.events.addAll(parsed); }
                    } else {
                        List<Task> parsed = ok ? tasks(data, id, batch.lists.get(id)) : null;
                        if (parsed == null) keepLast(batch, id, ok ? "unexpected response" : error);
                        else { batch.todoResults.put(id, parsed); batch.tasks.addAll(parsed); }
                    }
                    read(batch, index + 1);
                }});
            } catch (RuntimeException ex) {
                done.run();
                busy = false;
                keepLast(batch, id, ex.getMessage());
                read(batch, index + 1);
            }
        });
    }

    private void keepLast(Batch batch, String id, String error) {
        batch.failed.add(id + ": " + error);
        if (displayed == null || displayed.revision != batch.revision) return;
        List<Task> todos = displayed.todoResults.get(id);
        List<AgendaEvent> events = displayed.calendarResults.get(id);
        if (todos != null) { batch.todoResults.put(id, todos); batch.tasks.addAll(todos); }
        if (events != null) { batch.calendarResults.put(id, events); batch.events.addAll(events); }
    }

    private void render(Batch batch) {
        displayed = batch;
        Map<String, Object> display = settings;
        TodoDisplay style = new TodoDisplay(display, night);
        CombinedRows rows = new CombinedRows(batch.tasks, batch.events, batch.lists, style);
        List<Task> visible = rows.at(java.time.ZonedDateTime.now());
        String empty = batch.failed.isEmpty() ? emptyMessage(display) : "";
        String warning = batch.failed.isEmpty() ? "" : "Some sources could not be refreshed.";
        try {
            if (!visible.isEmpty() || !empty.isEmpty() || !warning.isEmpty()) {
                if (shown == null || !batch.sameContent(shown) || !empty.equals(shownEmpty)
                        || !warning.equals(shownWarning) || !java.util.Arrays.equals(night, shownNight)) {
                    Object action = display.get("tapAction");
                    Tap tap = !preview && action instanceof Map<?, ?> && !((Map<?, ?>) action).isEmpty()
                        ? new Tap() : null;
                    host.showOverlay(KEY, style.spec(tap != null), (context, theme) -> new TodoCard(context, theme, rows, empty, warning, style, tap));
                    shownTap = tap;
                    shown = batch;
                    shownEmpty = empty;
                    shownWarning = warning;
                    shownNight = night;
                }
            } else if (shown != null) {
                shownTap = null;
                host.hideOverlay(KEY);
                shown = null;
            }
            reportStatus((batch.failed.isEmpty() ? "Visible items: " + visible.size() : String.join("; ", batch.failed))
                + " · " + liveStatus(), !batch.failed.isEmpty() || !liveErrors.isEmpty());
        } catch (RuntimeException ex) {
            reportStatus("Could not show card: " + ex.getMessage(), true);
        }
    }

    private final class Tap implements Runnable {
        @Override public void run() {
            synchronized (TodoPlugin.this) {
                PluginHost session = host;
                if (session == null || shownTap != this || preview || !eligible()) return;
                try {
                    session.runAction("tapAction", (ok, data, error) -> {
                        synchronized (TodoPlugin.this) {
                            if (!ok && host == session && shownTap == this) session.log("Tap action failed: " + error);
                        }
                    });
                } catch (RuntimeException ex) {
                    session.log("Could not start tap action: " + ex.getClass().getSimpleName());
                }
            }
        }
    }

    static Map<String, Object> calendarMessage(String id, java.time.ZonedDateTime from, java.time.ZonedDateTime until) {
        Map<String, Object> request = message(id);
        request.put("domain", "calendar");
        request.put("service", "get_events");
        Map<String, String> dates = new LinkedHashMap<>();
        dates.put("start_date_time", java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(from));
        dates.put("end_date_time", java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(until));
        request.put("service_data", dates);
        return request;
    }

    static List<AgendaEvent> events(Object data, String id, java.time.ZoneId zone) {
        Object raw = field(field(field(data, "response"), id), "events");
        if (!(raw instanceof List)) return null;
        List<AgendaEvent> result = new ArrayList<>();
        for (Object item : (List<?>) raw) {
            AgendaEvent event = AgendaEvent.parse(item, zone, id);
            if (event != null) result.add(event);
        }
        return result;
    }

    static Map<String, Object> message(String selected) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("type", "call_service");
        request.put("domain", "todo");
        request.put("service", "get_items");
        request.put("target", Collections.singletonMap("entity_id", selected));
        request.put("service_data", Collections.singletonMap("status", Collections.singletonList("needs_action")));
        request.put("return_response", true);
        return request;
    }

    private static Object field(Object value, String key) {
        return value instanceof Map ? ((Map<?, ?>) value).get(key) : null;
    }

    static final class Task {
        final String title, description;
        final java.time.LocalDate date;
        final java.time.LocalTime time;
        final Map<?, ?> style;
        final Agenda.Item event;
        Task(Agenda.Item event, java.time.LocalDate date, Map<?, ?> style) {
            this.title = event.title;
            this.description = event.location;
            this.date = date;
            this.time = event.startTime;
            this.style = style;
            this.event = event;
        }
        Task(String title, String description, String due, Map<?, ?> style) {
            this.event = null;
            this.title = title;
            this.description = description;
            this.style = style;
            java.time.LocalDate day = null;
            java.time.LocalTime clock = null;
            try {
                if (due.length() == 10) day = java.time.LocalDate.parse(due);
                else if (!due.isEmpty()) {
                    java.time.LocalDateTime local;
                    try {
                        local = java.time.OffsetDateTime.parse(due).atZoneSameInstant(java.time.ZoneId.systemDefault()).toLocalDateTime();
                    } catch (java.time.format.DateTimeParseException noOffset) {
                        local = java.time.LocalDateTime.parse(due);
                    }
                    day = local.toLocalDate();
                    clock = local.toLocalTime();
                }
            } catch (java.time.format.DateTimeParseException invalid) { /* Treat unsupported deadlines as undated. */ }
            date = day;
            time = clock;
        }
    }

    static List<Task> tasks(Object data, String selected, Map<?, ?> style) {
        Object items = field(field(field(data, "response"), selected), "items");
        if (!(items instanceof List)) return null;
        List<Task> result = new ArrayList<>();
        for (Object item : (List<?>) items) {
            Object status = field(item, "status");
            String title = string(field(item, "summary"), "");
            if (!(status instanceof String) || title.trim().isEmpty()) return null;
            if ("needs_action".equals(status)) result.add(new Task(title, string(field(item, "description"), ""),
                string(field(item, "due"), ""), style));
        }
        return result;
    }

    static List<Task> visible(List<Task> tasks, java.time.LocalDate today, int days, int max, boolean undatedFirst) {
        List<Task> result = new ArrayList<>();
        for (Task task : tasks) {
            if ((task.date == null || task.date.isBefore(today.plusDays(days))) && !hidden(task)) result.add(task);
        }
        result.sort(java.util.Comparator.comparing((Task t) -> t.date,
            undatedFirst ? java.util.Comparator.<java.time.LocalDate>nullsFirst(java.util.Comparator.naturalOrder())
                : java.util.Comparator.<java.time.LocalDate>nullsLast(java.util.Comparator.naturalOrder())).thenComparing(t -> t.time,
            java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder())));
        return new ArrayList<>(result.subList(0, Math.min(max, result.size())));
    }

    private static String normalize(String text) {
        StringBuilder normalized = new StringBuilder(text.length());
        boolean space = false;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == 0xFE0E || cp == 0xFE0F) continue;
            if (Character.isSpaceChar(cp) || cp >= 9 && cp <= 13 || cp == 0x85) {
                space = normalized.length() > 0;
                continue;
            }
            if (space) normalized.append(' ');
            space = false;
            normalized.appendCodePoint(cp);
        }
        return normalized.toString().toLowerCase(java.util.Locale.ROOT);
    }

    private static boolean hidden(Task task) {
        Object rules = task.style.get("filters");
        if (!(rules instanceof List)) return false;
        String title = normalize(task.title);
        for (Object rule : (List<?>) rules) {
            String text = normalize(string(field(rule, "text"), ""));
            if (text.isEmpty()) continue;
            String mode = string(field(rule, "mode"), "Prefix");
            if ("Suffix".equals(mode) ? title.endsWith(text) : "Contains".equals(mode) ? title.contains(text) : title.startsWith(text)) return true;
        }
        return false;
    }

    private static String string(Object value, String fallback) { return value instanceof String ? (String) value : fallback; }
    private static int number(Object value, int fallback, int min, int max) {
        return value instanceof Number ? Math.max(min, Math.min(max, ((Number) value).intValue())) : fallback;
    }

    static String emptyMessage(Map<String, Object> settings) {
        String option = string(settings.get("whenEmpty"), "Hide the card");
        if ("Custom".equals(option)) return string(settings.get("emptyMessage"), "").trim();
        if ("Nothing to show".equals(option) || "No open tasks".equals(option)) return "Nothing to show";
        if ("All done for today".equals(option)) return "All done for today";
        return "";
    }

}