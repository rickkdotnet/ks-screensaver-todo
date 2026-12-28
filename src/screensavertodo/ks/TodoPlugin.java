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
    private boolean active, preview, blocked, saverKnown, playerShown;
    private Batch reading;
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
        playerShown = Boolean.TRUE.equals(data.get("nowPlaying"));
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
        publishStatus();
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
        saverKnown = true;
        if (active == value) { publishStatus(); return; }
        active = value;
        if (!preview) restart();
        publishStatus();
    }

    private boolean eligible() { return visibilityAllowed && (preview || active && !blocked); }

    @Override public synchronized void stop() {
        cancelPoll();
        cancelRender();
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
        active = preview = blocked = saverKnown = playerShown = false;
        reading = null;
        appearanceRevision = 0;
        night = null;
        displayed = shown = null;
        shownTap = null;
        lastStatus = null;
        publishedStatus = null;
        nextOverlayAt = Long.MIN_VALUE;
    }

    private void restart() {
        shownTap = null;
        cancelPoll();
        cancelRender();
        if (requests != null) requests.discardQueued();
        reading = null;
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
        if (host == null) return;
        if (!message.equals(lastStatus) || error != lastStatusError) {
            lastStatus = message;
            lastStatusError = error;
            if (error) host.log(message);
        }
        publishStatus();
    }

    private void publishStatus() {
        // Some KS releases rebuild the player on a plugin-state broadcast, closing
        // Now Playing and its screensaver. Defer host status writes until both are
        // gone; errors still reach the log immediately and the card keeps its warning.
        // Do not publish during startup before the initial screensaver read either.
        if (host == null || !sendStatus || !saverKnown || active || playerShown || lastStatus == null
                || lastStatus.equals(publishedStatus) && lastStatusError == publishedStatusError) return;
        host.status(lastStatus, lastStatusError);
        publishedStatus = lastStatus;
        publishedStatusError = lastStatusError;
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

    interface PollTimer {
        void schedule(Runnable task, long delay);
        void cancel(Runnable task);
        default long monotonicMillis() { return System.nanoTime() / 1_000_000L; }
        default java.time.ZonedDateTime now() { return java.time.ZonedDateTime.now(); }
    }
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
    private String lastStatus;
    private boolean lastStatusError;
    private String publishedStatus;
    private boolean publishedStatusError;
    private Runnable renderTick;
    private long nextOverlayAt = Long.MIN_VALUE;
    private long renderBackoff = 1_000;
    public TodoPlugin() { this(androidTimer(), true, true); }
    TodoPlugin(PollTimer timer) { this(timer, true, true); }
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
        if (lists.isEmpty()) return;
        int current = revision;
        poll = new Runnable() {
            @Override public void run() {
                synchronized (TodoPlugin.this) {
                    if (poll != this || host == null || revision != current || !eligible()) return;
                    poll = null;
                    // Reevaluate time-filtered visibility even when no view exists. Healthy
                    // to-do subscriptions need no extra HA read just because time passed.
                    if (displayed != null) render(displayed);
                    if (needsPoll()) {
                        refreshPending = true;
                        launch();
                    }
                    schedulePoll();
                }
            }
        };
        timer.schedule(poll, 60_000);
    }

    private boolean needsPoll() {
        return lists.keySet().stream().anyMatch(id -> id.startsWith("calendar.")
            || id.matches("todo[.][a-z0-9_]+") && (!subscriptions.containsValue(id) || liveErrors.containsKey(id)
                || displayed != null && displayed.failedSources.contains(id)));
    }

    private void liveFailure(String id, String error) {
        liveErrors.put(id, error);
        schedulePoll();
        if (displayed != null) render(displayed);
        reportStatus(liveStatus(), true);
    }

    private String liveStatus() {
        String status = "To-do updates: " + pushes + " · Calendar snapshots: " + calendarSnapshots.size()
            + " · Calendar updates: " + calendarPushes + (poll == null || !needsPoll() ? "" : " · Poll: 60s");
        return liveErrors.isEmpty() ? status : status + " · " + liveErrors;
    }

    // Coalesce events while a batch is running; keep the existing card during a live refresh.
    private void launch() {
        if (reading != null || !eligible() || !refreshPending) return;
        refreshPending = false;
        reading = new Batch(revision, lists, settings, timer.now());
        read(reading, 0);
    }

    private static final class Batch {
        final int revision;
        final Map<String, Map<?, ?>> lists;
        final List<String> ids;
        final List<Task> tasks = new ArrayList<>();
        final List<String> failed = new ArrayList<>();
        final java.util.Set<String> failedSources = new java.util.HashSet<>();
        final List<AgendaEvent> events = new ArrayList<>();
        final Map<String, List<Task>> todoResults = new LinkedHashMap<>();
        final Map<String, List<AgendaEvent>> calendarResults = new LinkedHashMap<>();
        final java.time.ZonedDateTime from, until;
        Batch(int revision, Map<String, Map<?, ?>> lists, Map<String, Object> settings, java.time.ZonedDateTime now) {
            java.time.ZoneId zone = now.getZone();
            java.time.LocalDate today = now.toLocalDate();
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
                        || !java.util.Objects.equals(a.date, b.date) || !java.util.Objects.equals(a.time, b.time)
                        || !java.util.Objects.equals(a.instant, b.instant)) return false;
            }
            return true;
        }
    }

    private void read(Batch batch, int index) {
        if (host == null || batch.revision != revision || reading != batch) return;
        if (index >= batch.ids.size()) {
            reading = null;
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
        request(done -> {
            if (host != session || batch.revision != revision || reading != batch) {
                done.run();
                return;
            }
            try {
                session.haCall(calendar ? calendarMessage(id, batch.from, batch.until) : message(id), (ok, data, error) -> { synchronized (this) {
                    done.run();
                    if (host != session || batch.revision != revision || reading != batch) return;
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
                if (host != session || batch.revision != revision || reading != batch) return;
                keepLast(batch, id, ex.getMessage());
                read(batch, index + 1);
            }
        });
    }

    private void keepLast(Batch batch, String id, String error) {
        batch.failed.add(id + ": " + error);
        batch.failedSources.add(id);
        if (displayed == null || displayed.revision != batch.revision) return;
        List<Task> todos = displayed.todoResults.get(id);
        List<AgendaEvent> events = displayed.calendarResults.get(id);
        if (todos != null) { batch.todoResults.put(id, todos); batch.tasks.addAll(todos); }
        if (events != null) { batch.calendarResults.put(id, events); batch.events.addAll(events); }
    }

    private void cancelRender() {
        if (renderTick != null) timer.cancel(renderTick);
        renderTick = null;
        renderBackoff = 1_000;
    }

    /** One trailing publication, always of the newest batch and appearance. */
    private void scheduleRender(long delay) {
        if (renderTick != null) return;
        int current = revision;
        PluginHost session = host;
        renderTick = new Runnable() {
            @Override public void run() {
                synchronized (TodoPlugin.this) {
                    if (renderTick != this || host != session || revision != current || !eligible()) return;
                    renderTick = null;
                    if (displayed != null) render(displayed);
                }
            }
        };
        timer.schedule(renderTick, delay);
    }

    private void render(Batch batch) {
        if (host == null || batch.revision != revision || !eligible()) return;
        displayed = batch;
        if (renderTick != null) return;
        Map<String, Object> display = settings;
        TodoDisplay style = new TodoDisplay(display, night);
        CombinedRows rows = new CombinedRows(batch.tasks, batch.events, batch.lists, style);
        List<Task> visible = rows.at(timer.now());
        String empty = batch.failed.isEmpty() ? emptyMessage(display) : "";
        String warning = !batch.failed.isEmpty() ? "Some sources could not be refreshed."
            : liveErrors.isEmpty() ? "" : "Live updates unavailable; using refresh fallback.";
        try {
            if (!visible.isEmpty() || !empty.isEmpty() || !warning.isEmpty()) {
                if (shown == null || !batch.sameContent(shown) || !empty.equals(shownEmpty)
                        || !warning.equals(shownWarning) || !java.util.Arrays.equals(night, shownNight)) {
                    // The host's eight overlay changes/s limit is separate from HA's
                    // request allowance. Five/s leaves headroom and keeps the final update.
                    long now = timer.monotonicMillis();
                    if (requests != null && nextOverlayAt != Long.MIN_VALUE && now < nextOverlayAt) {
                        scheduleRender(nextOverlayAt - now);
                        return;
                    }
                    Object action = display.get("tapAction");
                    boolean customAction = action instanceof Map<?, ?> && !((Map<?, ?>) action).isEmpty();
                    boolean passThrough = "Normal screensaver behavior".equals(display.get("tapBehavior"));
                    Tap tap = preview || passThrough ? null : new Tap(customAction);
                    nextOverlayAt = now + 200;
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
            renderBackoff = 1_000;
            reportStatus((batch.failed.isEmpty() ? "Visible items: " + visible.size() : String.join("; ", batch.failed))
                + " · " + liveStatus(), !batch.failed.isEmpty() || !liveErrors.isEmpty());
        } catch (RuntimeException ex) {
            reportStatus("Could not show card: " + ex.getMessage(), true);
            scheduleRender(renderBackoff);
            renderBackoff = Math.min(60_000, renderBackoff * 2);
        }
    }

    private final class Tap implements Runnable {
        private final boolean customAction;
        Tap(boolean customAction) { this.customAction = customAction; }
        @Override public void run() {
            synchronized (TodoPlugin.this) {
                PluginHost session = host;
                if (session == null || shownTap != this || preview || !eligible()) return;
                try {
                    PluginHost.CommandCallback callback = (ok, data, error) -> {
                        synchronized (TodoPlugin.this) {
                            if (!ok && host == session && shownTap == this) session.log("Tap action failed: " + error);
                        }
                    };
                    if (customAction) session.runAction("tapAction", callback);
                    else session.executeCommand("openCalendar", Collections.emptyMap(), callback);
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
        /** Timed deadline/event start; null for date-only, all-day and undated rows. */
        final java.time.Instant instant;
        final Map<?, ?> style;
        final Agenda.Item event;
        Task(Agenda.Item event, java.time.LocalDate date, Map<?, ?> style) {
            this.title = event.title;
            this.description = event.location;
            this.date = date;
            this.time = event.startTime;
            this.instant = event.start;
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
            java.time.Instant deadline = null;
            java.time.ZoneId zone = java.time.ZoneId.systemDefault();
            try {
                if (due.length() == 10) day = java.time.LocalDate.parse(due);
                else if (!due.isEmpty()) {
                    try {
                        deadline = java.time.OffsetDateTime.parse(due).toInstant();
                    } catch (java.time.format.DateTimeParseException noOffset) {
                        // Local deadlines use the kiosk zone, including its DST gap/fold rules.
                        deadline = java.time.LocalDateTime.parse(due).atZone(zone).toInstant();
                    }
                    java.time.ZonedDateTime local = deadline.atZone(zone);
                    day = local.toLocalDate();
                    clock = local.toLocalTime();
                }
            } catch (java.time.format.DateTimeParseException invalid) { /* Treat unsupported deadlines as undated. */ }
            date = day;
            time = clock;
            instant = deadline;
        }

        private Task(Task original, java.time.ZonedDateTime local) {
            title = original.title;
            description = original.description;
            style = original.style;
            event = original.event;
            instant = original.instant;
            date = local.toLocalDate();
            time = local.toLocalTime();
        }

        /** Refresh presentation after a zone change without reinterpreting a deadline's instant. */
        Task inZone(java.time.ZoneId zone) {
            if (event != null || instant == null) return this;
            java.time.ZonedDateTime local = instant.atZone(zone);
            return date.equals(local.toLocalDate()) && time.equals(local.toLocalTime()) ? this : new Task(this, local);
        }

        static java.util.Comparator<Task> order(boolean undatedFirst) {
            java.util.Comparator<java.time.LocalDate> dates = undatedFirst
                ? java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder())
                : java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder());
            // Date-only and all-day rows lead their date; repeated wall-clock hours sort by instant.
            return java.util.Comparator.comparing((Task t) -> t.date, dates)
                .thenComparing(t -> t.instant, java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder()));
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
        return visible(tasks, today.atStartOfDay(java.time.ZoneId.systemDefault()), days, max, undatedFirst);
    }

    static List<Task> visible(List<Task> tasks, java.time.ZonedDateTime now, int days, int max, boolean undatedFirst) {
        List<Task> result = new ArrayList<>();
        java.time.LocalDate end = now.toLocalDate().plusDays(days);
        for (Task original : tasks) {
            Task task = original.inZone(now.getZone());
            if ((task.date == null || task.date.isBefore(end)) && !hidden(task)) result.add(task);
        }
        result.sort(Task.order(undatedFirst));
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
        return java.text.Normalizer.normalize(normalized.toString().toLowerCase(java.util.Locale.ROOT),
            java.text.Normalizer.Form.NFC);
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