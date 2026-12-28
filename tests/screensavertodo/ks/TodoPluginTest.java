package screensavertodo.ks;

import java.lang.reflect.Proxy;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import me.jxl.kiosk.plugins.PluginHost;

public final class TodoPluginTest {
    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    private static Map<String, Object> item(String title, String due) {
        Map<String, Object> result = new HashMap<>();
        result.put("summary", title);
        result.put("status", "needs_action");
        result.put("due", due);
        return result;
    }

    private static Object response(List<?> items) {
        return Collections.singletonMap("response", Collections.singletonMap("todo.grocery",
            Collections.singletonMap("items", items)));
    }

    private static void testRequestPacing() {
        Runnable[] tick = {null};
        HaRequests queue = new HaRequests(new TodoPlugin.PollTimer() {
            public void schedule(Runnable task, long delay) {
                check(delay >= 60 && tick[0] == null, "one paced dispatch at a time");
                tick[0] = task;
            }
            public void cancel(Runnable task) { if (task == tick[0]) tick[0] = null; }
        }, new Object());
        List<Runnable> replies = new java.util.ArrayList<>();
        for (int i = 0; i < 24; i++) queue.submit(replies::add);
        while (tick[0] != null) { Runnable run = tick[0]; tick[0] = null; run.run(); }
        check(replies.size() == 6, "burst leaves pending-request headroom");
        for (int i = 0; i < 18; i++) {
            replies.get(i).run();
            Runnable run = tick[0]; tick[0] = null; run.run();
        }
        check(replies.size() == 24 && tick[0] == null, "all maximum-configuration requests drain in order");
        queue.submit(replies::add);
        replies.get(18).run();
        Runnable staleTick = tick[0];
        queue.clear();
        staleTick.run();
        check(tick[0] == null && replies.size() == 24, "stop discards queued requests");
    }

    private static void testTodoFallback() throws ReflectiveOperationException {
        Runnable[] poll = {null};
        int[] reads = {0};
        TodoPlugin probe = new TodoPlugin(new TodoPlugin.PollTimer() {
            public void schedule(Runnable task, long delay) { check(delay == 60_000, "fallback poll interval"); poll[0] = task; }
            public void cancel(Runnable task) { if (task == poll[0]) poll[0] = null; }
        }, true, false);
        PluginHost host = (PluginHost) Proxy.newProxyInstance(PluginHost.class.getClassLoader(),
            new Class<?>[] {PluginHost.class}, (proxy, method, args) -> {
                if (method.getName().equals("executeCommand")) {
                    ((PluginHost.CommandCallback) args[2]).onResult(true,
                        "isScreensaverActive".equals(args[0]) ? Boolean.FALSE : Map.of(), null);
                } else if (method.getName().equals("haCall")) {
                    boolean ok = ++reads[0] != 2;
                    ((PluginHost.CommandCallback) args[1]).onResult(ok,
                        response(List.of(item("Cached to-do", ""))), ok ? null : "Offline");
                } else if (method.getName().equals("haSubscribe")) {
                    ((PluginHost.CommandCallback) args[2]).onResult(false, null, "Subscription refused");
                }
                return null;
            });
        probe.start(host, Map.of("lists", List.of(Map.of("entity", "todo.grocery"))));
        probe.execute("preview", Map.of());
        check(reads[0] == 1 && poll[0] != null, "a to-do-only card falls back to polling after subscription failure");
        poll[0].run();
        java.lang.reflect.Field displayed = TodoPlugin.class.getDeclaredField("displayed");
        displayed.setAccessible(true);
        Object batch = displayed.get(probe);
        java.lang.reflect.Field tasks = batch.getClass().getDeclaredField("tasks");
        tasks.setAccessible(true);
        check(reads[0] == 2 && ((List<?>) tasks.get(batch)).size() == 1, "failed read retains the last valid to-do");
        poll[0].run();
        check(reads[0] == 3, "fallback continues until visibility ends");
        probe.execute("hide", Map.of());
        check(poll[0] == null, "hide cancels fallback");
        probe.stop();
    }

    private static void testVignette() {
        Map<String, Object> values = new HashMap<>();
        check(new TodoDisplay(values, null).vignette(), "vignette is on by default");
        values.put("vignette", false);
        check(!new TodoDisplay(values, null).vignette(), "saved off setting keeps the solid background");
        check(new TodoDisplay(values, null).spec().inset() == 24, "plain card retains its inset");
        values.put("vignette", true);
        check(new TodoDisplay(values, null).spec().inset() == 0, "corner vignette starts at the screen edge");
        TodoDisplay custom = new TodoDisplay(Map.of("vignette", true, "corner", "Custom", "x", 37), null);
        check(!custom.widgetCorner() && custom.spec().offsetX() == 37, "custom placement remains independent");
        check(new TodoDisplay(values, null).vignette(), "explicitly enabled vignette is drawn");
        TodoDisplay night = new TodoDisplay(values, new int[] {0xFFFFFFFF, 0xFF123456});
        check(night.vignette() && night.glass() == 0x80123456, "vignette reuses night color and opacity");
        values.put("opacity", 0);
        check(!new TodoDisplay(values, null).vignette(), "zero opacity stays transparent");
    }

    public static void main(String[] args) throws ReflectiveOperationException {
        testVignette();
        TodoDisplay dateSize = new TodoDisplay(Map.of("weekdaySize", 18, "monthSize", 12), null);
        check(dateSize.textSize("weekdaySize", 15) == 18 && dateSize.textSize("monthSize", 13) == 18,
            "weekday and month share the retained weekday setting");
        TodoDisplay defaults = new TodoDisplay(Map.of(), null);
        check(defaults.spec().anchor().equals(me.jxl.kiosk.plugins.OverlaySpec.TOP_LEFT), "default position is top left");
        check(new TodoDisplay(Map.of("corner", "Top right"), null).spec().anchor()
            .equals(me.jxl.kiosk.plugins.OverlaySpec.TOP_RIGHT), "saved top-right position still works");
        check(defaults.formatTime(java.time.LocalTime.of(13, 30)).equals("13:30"), "default task clock is 24-hour");
        check(AgendaSettings.parse(Map.of()).clock24, "default calendar clock is 24-hour");
        testRequestPacing();
        Map<String, Object> colors = new HashMap<>();
        colors.put("customTextColors", true);
        colors.put("weekdayColor", "#123456");
        TodoDisplay display = new TodoDisplay(colors, null);
        LocalDate sample = LocalDate.of(2026, 3, 2);
        CardStrings dateLabels = new CardStrings();
        String[] weekdays = {"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"};
        for (int i = 0; i < weekdays.length; i++) {
            check(dateLabels.weekday(sample.plusDays(i)).equals(weekdays[i]), "three-letter English weekday");
        }
        for (int month = 1; month <= 12; month++) {
            String label = dateLabels.month(sample.withMonth(month));
            check(!label.isEmpty() && !label.endsWith("."), "month abbreviation without trailing period");
        }
        check(display.textColor("weekdaySize", 0) == 0xFF123456, "custom color applied");
        check(new TodoDisplay(colors, new int[] {1, 2}).textColor("weekdaySize", 1) == 1, "night color takes priority");
        check(new TodoDisplay(Collections.emptyMap(), null).textColor("weekdaySize", 2) == 2, "default color preserved");
        check(dateLabels.today().equals("Today") && dateLabels.month(sample).equals("Mar"), "English labels on any system locale");
        check(TodoDisplay.WIDGET_SHADOW_COLOR == 0xDD000000 && TodoDisplay.WIDGET_SHADOW_BLUR_DP == 4f
            && TodoDisplay.WIDGET_SHADOW_Y_DP == 2f, "matches stock widget shadow parameters");
        check(defaults.flag("textShadow") && !new TodoDisplay(Map.of("textShadow", false), null).flag("textShadow"),
            "text shadow defaults on but can be disabled");
        check(defaults.systemFont() == null && defaults.fontWeight(500) == 500, "theme font and role weight by default");
        TodoDisplay type = new TodoDisplay(Map.of("fontFamily", "Condensed", "fontWeight", "Black"), null);
        check("sans-serif-condensed".equals(type.systemFont()) && type.fontWeight(400) == 900
            && type.fontWeight(700) == 900, "chosen family and weight override role defaults");
        check(new TodoDisplay(Collections.singletonMap("undatedOrder", "Above"), null).undatedFirst(), "English above setting");
        check(new TodoDisplay(Collections.singletonMap("maxWidth", 600), null).spec().width() == 600,
            "configured width is requested from the kiosk host");
        check(defaults.spec().width() == 320, "default maximum width is 320 dp");
        TodoDisplay sharedSize = new TodoDisplay(Map.of("detailSize", 21, "relativeSize", 12,
            "customTextColors", true, "relativeColor", "#123456"), null);
        check(sharedSize.textSize("detailSize", 14) == 21 && sharedSize.textSize("relativeSize", 14) == 21,
            "countdown uses the detail size even if an old countdown size is present");
        check(sharedSize.textColor("relativeSize", 0) == 0xFF123456, "countdown color remains independent");
        check(new TodoDisplay(Map.of("maxWidth", 0), null).spec().width() == -1,
            "zero width preserves content sizing");
        Map<String, String> rule = new HashMap<>();
        rule.put("mode", "Contains");
        rule.put("text", "  PRIVATE\u00A0  🛒\uFE0F NOTE  ");
        List<TodoPlugin.Task> tasks = TodoPlugin.tasks(response(Arrays.asList(item("Far", "2026-12-10"),
            item("No date", ""), item("Overdue", "2026-11-30"), item("Private\t🛒\nNote", "2026-12-01"),
            item("Today", "2026-12-01T13:00:00"))), "todo.grocery",
            Collections.singletonMap("filters", Collections.singletonList(rule)));
        List<TodoPlugin.Task> visible = TodoPlugin.visible(tasks, LocalDate.parse("2026-12-01"), 1, 2, false);
        check(visible.size() == 2 && visible.get(0).title.equals("Overdue") && visible.get(1).title.equals("Today"), "filter before limit and sort by deadline");
        check(TodoPlugin.visible(tasks, LocalDate.parse("2026-12-01"), 1, 5, false).get(2).title.equals("No date"), "undated tasks remain visible");
        check(TodoPlugin.visible(tasks, LocalDate.parse("2026-12-01"), 1, 1, true).get(0).title.equals("No date"), "undated first before limit");
        check(new TodoDisplay(Collections.singletonMap("undatedHeading", "   "), null).undatedHeading().isEmpty(), "blank heading hidden");
        check(new TodoDisplay(Collections.singletonMap("undatedHeading", " Later  "), null).undatedHeading().equals("Later"), "custom heading trimmed");
        check(new TodoDisplay(Collections.singletonMap("undatedOrder", "Boven"), null).undatedFirst(), "above setting");
        check(!new TodoDisplay(Collections.emptyMap(), null).undatedFirst(), "below by default");
        check(TodoPlugin.tasks(null, "todo.grocery", Collections.emptyMap()) == null, "invalid is not empty");

        java.time.ZonedDateTime now = java.time.ZonedDateTime.parse("2026-12-01T10:00:00+01:00");
        Map<String, Object> calendar = new HashMap<>();
        calendar.put("calendar", "calendar.test");
        Map<String, Object> config = new HashMap<>();
        config.put("calendars", Collections.singletonList(calendar));
        config.put("clock", "24-hour");
        Map<String, Object> raw = new HashMap<>();
        raw.put("summary", "Meeting");
        raw.put("start", "2026-12-01T12:00:00+01:00");
        raw.put("end", "2026-12-01T12:30:00+01:00");
        AgendaEvent meeting = AgendaEvent.parse(raw, now.getZone(), "calendar.test");
        CombinedRows combined = new CombinedRows(tasks, Collections.singletonList(meeting),
            Collections.singletonMap("calendar.test", calendar), new TodoDisplay(config, null));
        List<TodoPlugin.Task> mixed = combined.at(now);
        check(mixed.get(0).title.equals("Overdue") && mixed.get(1).title.equals("Meeting")
            && mixed.get(2).title.equals("Today"), "appointments and tasks interleave by date and time");
        check(mixed.get(1).event.time.equals("12:00 - 12:30"), "agenda end time and shared clock format");
        check(new TodoDisplay(config, null).formatTime(java.time.LocalTime.of(13, 30)).equals("13:30"), "24-hour to-do deadline");
        Map<String, Object> clock12 = new HashMap<>(config);
        clock12.put("clock", "12-hour");
        TodoDisplay display12 = new TodoDisplay(clock12, null);
        check(display12.formatTime(java.time.LocalTime.of(13, 30)).equals("1:30 PM"), "12-hour English to-do deadline");
        check(new CombinedRows(Collections.emptyList(), List.of(meeting), Map.of("calendar.test", calendar), display12)
            .at(now).get(0).event.time.equals("12:00 PM - 12:30 PM"), "12-hour agenda clock without any to-do list");
        check(combined.at(now.plusHours(3)).stream().noneMatch(row -> row.event != null), "ended appointment drops out");
        check("get_events".equals(TodoPlugin.calendarMessage("calendar.test", now, now.plusDays(1)).get("service")), "calendar API request");

        TodoPlugin plugin = new TodoPlugin(new TodoPlugin.PollTimer() {
            public void schedule(Runnable task, long delay) { check(delay == 60_000, "healthy to-do keeps a local visibility timer"); }
            public void cancel(Runnable task) { }
        }, false, false);
        PluginHost.CommandCallback[] pending = new PluginHost.CommandCallback[1];
        int[] reads = {0};
        String[] subscription = {null};
        String[] entityWatch = {null};
        boolean[] shown = {false};
        int[] shows = {0};
        int[] hides = {0};
        boolean[] revoked = {false};
        boolean[] touchable = {false};
        int[] calendarOpens = {0};
        int[] actions = {0};
        java.lang.reflect.Field shownTap = TodoPlugin.class.getDeclaredField("shownTap");
        shownTap.setAccessible(true);
        PluginHost host = (PluginHost) Proxy.newProxyInstance(PluginHost.class.getClassLoader(),
            new Class<?>[] {PluginHost.class}, (proxy, method, values) -> {
                check(!revoked[0], "host must not be used after revocation");
                switch (method.getName()) {
                    case "subscribe":
                        if (((String) values[0]).startsWith("ha.entity.")) entityWatch[0] = (String) values[0];
                        break;
                    case "unsubscribe":
                        check(values[0].equals(entityWatch[0]), "unsubscribe the previous visibility entity");
                        entityWatch[0] = null;
                        break;
                    case "haCall": reads[0]++; pending[0] = (PluginHost.CommandCallback) values[1]; break;
                    case "haSubscribe":
                        check("todo/item/subscribe".equals(((Map<?, ?>) values[1]).get("type")), "item subscription type");
                        subscription[0] = (String) values[0];
                        ((PluginHost.CommandCallback) values[2]).onResult(true, null, null);
                        break;
                    case "haUnsubscribe": subscription[0] = null; break;
                    case "showOverlay":
                        shows[0]++;
                        shown[0] = true;
                        touchable[0] = ((me.jxl.kiosk.plugins.OverlaySpec) values[1]).touchable();
                        break;
                    case "executeCommand":
                        if ("isScreensaverActive".equals(values[0]) || "getScreensaverAppearance".equals(values[0])) break;
                        check("openCalendar".equals(values[0]) && ((Map<?, ?>) values[1]).isEmpty(),
                            "tap opens the built-in calendar with no arguments");
                        calendarOpens[0]++;
                        ((PluginHost.CommandCallback) values[2]).onResult(true, null, null);
                        break;
                    case "runAction":
                        check("tapAction".equals(values[0]), "dispatch only the native saved action key");
                        actions[0]++;
                        ((PluginHost.CommandCallback) values[1]).onResult(true, null, null);
                        break;
                    case "hideOverlay": hides[0]++; shown[0] = false; break;
                    case "status": throw new AssertionError("explicit silent test mode must not publish host status");
                    default: break;
                }
                return null;
            });
        Map<String, Object> taskConfig = Map.of("lists", List.of(Map.of("entity", "todo.grocery")),
            "tapAction", Map.of(), "tapCalendarFallback", false); // Obsolete switch must not suppress the empty-picker fallback.
        plugin.start(host, Map.of("entity", "todo.grocery", "lists", Collections.emptyList()));
        plugin.onEvent("ks.screensaver.state", Map.of("active", true));
        check(reads[0] == 0 && subscription[0] == null && !shown[0], "empty lists ignore the retired default entity");
        plugin.onEvent("ks.screensaver.state", Map.of("active", false));
        plugin.configure(taskConfig);
        check(reads[0] == 0, "no HA reads before screensaver or preview");
        check(hides[0] == 0, "startup does not hide a nonexistent overlay");
        plugin.onEvent("ks.screensaver.state", Collections.singletonMap("active", true));
        check(reads[0] == 1, "start fetch");
        plugin.onEvent("ks.screensaver.state", Collections.singletonMap("active", false));
        pending[0].onResult(true, response(Collections.singletonList(item("Late", ""))), null);
        check(!shown[0], "late reply after stop must not display");
        plugin.onEvent("ks.screensaver.state", Collections.singletonMap("active", true));
        pending[0].onResult(true, response(Collections.singletonList(item("Visible", ""))), null);
        check(shown[0], "active screensaver displays tasks");
        check(touchable[0] && shownTap.get(plugin) != null && calendarOpens[0] == 0,
            "default tap is armed without opening the calendar");
        ((Runnable) shownTap.get(plugin)).run();
        check(calendarOpens[0] == 1 && actions[0] == 0, "default tap opens calendar, not a saved action");
        check(subscription[0] != null, "subscribed while visible");
        String push = "ks.ha.subscription." + subscription[0];
        int beforeShows = shows[0];
        plugin.onEvent(push, Collections.singletonMap("type", "event"));
        pending[0].onResult(true, response(Collections.singletonList(item("Visible", ""))), null);
        check(shown[0] && shows[0] == beforeShows, "unchanged refresh keeps the existing overlay");
        plugin.onEvent(push, Collections.singletonMap("type", "event"));
        pending[0].onResult(true, response(Collections.singletonList(item("Renamed", ""))), null);
        check(shows[0] == beforeShows + 1, "changed refresh updates the overlay");
        int before = reads[0];
        plugin.onEvent(push, Collections.singletonMap("type", "event"));
        plugin.onEvent(push, Collections.singletonMap("type", "event"));
        check(reads[0] == before + 1 && shown[0], "refresh without hiding existing card");
        pending[0].onResult(true, response(Collections.emptyList()), null);
        check(reads[0] == before + 2 && !shown[0], "coalesced refresh and empty card removed");
        pending[0].onResult(true, response(Collections.singletonList(item("Visible again", ""))), null);
        plugin.onEvent("ks.screensaver.state", Collections.singletonMap("active", false));
        check(!shown[0], "stopping screensaver hides tasks");
        plugin.onEvent(push, Collections.singletonMap("type", "event"));
        check(subscription[0] == null && reads[0] == before + 2, "unsubscribe and ignore stale events");
        plugin.execute("preview", Collections.emptyMap());
        pending[0].onResult(true, response(Collections.singletonList(item("Preview", ""))), null);
        check(shown[0], "preview works on dashboard");
        plugin.execute("hide", Collections.emptyMap());
        check(!shown[0], "preview can be closed");

        String appearance = "ks.screensaver.appearance";
        String saver = "ks.screensaver.state";
        plugin.onEvent(appearance, Map.of("nowPlaying", true));
        int beforePlayer = reads[0];
        plugin.onEvent(saver, Map.of("active", true));
        check(!shown[0] && reads[0] == beforePlayer, "older host: full-screen player keeps the card hidden");
        plugin.onEvent(appearance, Map.of("nowPlaying", true, "nowPlayingShared", true));
        check(reads[0] == beforePlayer + 1, "shared Now Playing shows tasks without reopening the screensaver");
        pending[0].onResult(true, response(Collections.singletonList(item("Beside music", ""))), null);
        check(shown[0], "card visible beside the player");
        plugin.onEvent(appearance, Map.of("nowPlaying", true, "nowPlayingShared", false));
        check(!shown[0], "falling back to full-screen player hides the card");
        plugin.onEvent(appearance, Map.of("nowPlaying", true, "nowPlayingShared", true, "widgetsHidden", true));
        check(!shown[0] && reads[0] == beforePlayer + 1, "shared layout respects hidden night widgets");
        plugin.onEvent(appearance, Map.of("nowPlaying", true, "nowPlayingShared", true, "view", "blank"));
        check(!shown[0] && reads[0] == beforePlayer + 1, "shared layout respects blank screensaver");
        plugin.onEvent(appearance, Map.of("nowPlaying", false));
        pending[0].onResult(true, response(Collections.singletonList(item("After music", ""))), null);
        check(shown[0], "ending Now Playing restores the card");
        plugin.onEvent(saver, Map.of("active", false));

        int beforeSwitch = reads[0];
        int beforeHidden = hides[0];
        plugin.configure(Map.of("visibilitySwitch", "switch.esphome_todo", "lists", taskConfig.get("lists")));
        String switchEvent = "ks.ha.entity.switch.esphome_todo";
        check("ha.entity.switch.esphome_todo".equals(entityWatch[0]), "watch even while hidden");
        plugin.onEvent("ks.screensaver.state", Collections.singletonMap("active", true));
        plugin.execute("preview", Collections.emptyMap());
        check(reads[0] == beforeSwitch, "unknown initial state blocks both screensaver and preview");
        plugin.execute("hide", Collections.emptyMap());
        check(hides[0] == beforeHidden, "blocked screensaver and preview do not hide a nonexistent overlay");
        Map<String, Object> switchState = new HashMap<>();
        switchState.put("status", "available");
        switchState.put("state", "on");
        plugin.onEvent(switchEvent, switchState);
        check(reads[0] == beforeSwitch + 1, "on resumes data fetch without a screensaver restart");
        pending[0].onResult(true, response(Collections.singletonList(item("Visible", ""))), null);
        check(shown[0], "on shows the card");
        switchState.put("state", "off");
        plugin.onEvent(switchEvent, switchState);
        check(!shown[0] && subscription[0] == null && entityWatch[0] != null, "off hides only the card and keeps watching the switch");
        switchState.put("state", "on");
        plugin.onEvent(switchEvent, switchState);
        PluginHost.CommandCallback late = pending[0];
        switchState.put("status", "unavailable");
        plugin.onEvent(switchEvent, switchState);
        late.onResult(true, response(Collections.singletonList(item("Late", ""))), null);
        check(!shown[0], "unavailable blocks late results");
        plugin.configure(Map.of("visibilitySwitch", "input_boolean.todo", "lists", taskConfig.get("lists")));
        switchState.put("status", "available");
        plugin.onEvent(switchEvent, switchState);
        check("ha.entity.input_boolean.todo".equals(entityWatch[0]) && !shown[0] && subscription[0] == null, "old switch cannot reopen card");
        plugin.configure(taskConfig);
        pending[0].onResult(true, response(Collections.singletonList(item("Default", ""))), null);
        check(entityWatch[0] == null && shown[0], "clearing setting restores original behavior");
        plugin.execute("preview", Collections.emptyMap());
        check(subscription[0] != null, "preview keeps a live subscription");
        pending[0].onResult(true, response(List.of(item("Preview before reconfigure", ""))), null);
        Map<String, Object> actionConfig = new HashMap<>(taskConfig);
        actionConfig.put("tapAction", Map.of("opaque", true));
        plugin.configure(actionConfig);
        pending[0].onResult(true, response(List.of(item("Action preview", ""))), null);
        check(!touchable[0] && shownTap.get(plugin) == null, "configured action is disabled in preview");
        plugin.execute("hide", Collections.emptyMap());
        pending[0].onResult(true, response(List.of(item("Action live", ""))), null);
        Runnable tap = (Runnable) shownTap.get(plugin);
        check(touchable[0] && tap != null && actions[0] == 0, "configured action enables touch without dispatching");
        tap.run();
        check(actions[0] == 1 && calendarOpens[0] == 1, "saved action overrides the calendar fallback");
        Map<String, Object> passive = new HashMap<>(actionConfig);
        passive.put("tapBehavior", "Normal screensaver behavior");
        plugin.configure(passive);
        pending[0].onResult(true, response(List.of(item("Passive", ""))), null);
        check(shown[0] && !touchable[0] && shownTap.get(plugin) == null,
            "normal screensaver behavior passes taps through even with a saved action");
        tap.run();
        check(actions[0] == 1 && calendarOpens[0] == 1, "old tap cannot dispatch after enabling passthrough");
        plugin.configure(actionConfig);
        pending[0].onResult(true, response(List.of(item("Replacement", ""))), null);
        check(touchable[0] && shownTap.get(plugin) != null, "switching back restores the saved action");
        tap.run();
        check(actions[0] == 1, "stale tap ignored after reconfigure");
        Runnable latestTap = (Runnable) shownTap.get(plugin);
        revoked[0] = true;
        plugin.stop();
        latestTap.run();
        check(actions[0] == 1, "tap ignored after stop");
        pending[0].onResult(true, response(Collections.emptyList()), null);
        Runnable[] scheduled = {null};
        TodoPlugin calendarPlugin = new TodoPlugin(new TodoPlugin.PollTimer() {
            public void schedule(Runnable task, long delay) { check(delay == 60_000, "calendar poll interval"); scheduled[0] = task; }
            public void cancel(Runnable task) { if (scheduled[0] == task) scheduled[0] = null; }
        }, true, false);
        Map<String, Object> calendarConfig = new HashMap<>(config);

        String[] watch = {null};
        String[] status = {""};
        int[] agendaReads = {0};
        boolean[] agendaShown = {false};
        boolean[] failAgenda = {false};
        PluginHost calendarHost = (PluginHost) Proxy.newProxyInstance(PluginHost.class.getClassLoader(),
            new Class<?>[] {PluginHost.class}, (proxy, method, values) -> {
                if (method.getName().equals("executeCommand")) {
                    ((PluginHost.CommandCallback) values[2]).onResult(true,
                        "isScreensaverActive".equals(values[0]) ? Boolean.FALSE : Map.of(), null);
                } else if (method.getName().equals("haCall")) {
                    agendaReads[0]++;
                    check("calendar".equals(((Map<?, ?>) values[0]).get("domain")), "no to-do reads without selected lists");
                    ((PluginHost.CommandCallback) values[1]).onResult(!failAgenda[0], Collections.singletonMap("response",
                        Collections.singletonMap("calendar.test", Collections.singletonMap("events", Collections.emptyList()))), null);
                } else if (method.getName().equals("haSubscribe")) {
                    Map<?, ?> request = (Map<?, ?>) values[1];
                    if ("calendar/event/subscribe".equals(request.get("type"))) {
                        check("calendar.test".equals(request.get("entity_id")) && request.containsKey("start") && request.containsKey("end"), "calendar subscription window");
                        watch[0] = (String) values[0];
                    }
                } else if (method.getName().equals("showOverlay")) agendaShown[0] = true;
                else if (method.getName().equals("hideOverlay")) agendaShown[0] = false;
                else if (method.getName().equals("status")) status[0] = (String) values[0];
                return null;
            });
        calendarPlugin.start(calendarHost, calendarConfig);
        calendarPlugin.execute("preview", Collections.emptyMap());
        check(watch[0] != null && agendaReads[0] == 1, "calendar gets seed read and subscription");
        Map<String, Object> notification = new HashMap<>();
        notification.put("type", "event");
        notification.put("event", Collections.singletonMap("events", Collections.emptyList()));
        String watchEvent = "ks.ha.subscription." + watch[0];
        calendarPlugin.onEvent(watchEvent, notification);
        check(status[0].contains("Calendar snapshots: 1 · Calendar updates: 0"), "initial snapshot is not a live update");
        calendarPlugin.onEvent(watchEvent, notification);
        check(status[0].contains("Calendar updates: 1") && agendaReads[0] == 3, "calendar push triggers a refresh");
        check(scheduled[0] != null, "calendar poll scheduled without an admin trigger");
        Runnable tick = scheduled[0];
        tick.run();
        check(agendaReads[0] == 4 && status[0].contains("Calendar updates: 1"), "poll refreshes without counting as push");
        calendarPlugin.execute("hide", Collections.emptyMap());
        scheduled[0] = null;
        tick.run();
        calendarPlugin.onEvent(watchEvent, notification);
        check(agendaReads[0] == 4 && scheduled[0] == null, "old calendar push and timer ignored after hide");
        check(!agendaShown[0], "default empty policy hides the card");
        calendarConfig.put("whenEmpty", "Nothing to show");
        calendarPlugin.configure(calendarConfig);
        calendarPlugin.execute("preview", Collections.emptyMap());
        check(agendaShown[0], "generic empty message displays with no agenda events or to-dos");
        failAgenda[0] = true;
        calendarPlugin.onEvent("ks.ha.subscription." + watch[0], notification);
        java.lang.reflect.Field shownWarning = TodoPlugin.class.getDeclaredField("shownWarning");
        shownWarning.setAccessible(true);
        check(agendaShown[0] && !((String) shownWarning.get(calendarPlugin)).isEmpty(),
            "failed calendar read shows a warning instead of the empty result");
        calendarPlugin.stop();
        testTodoFallback();
        System.out.println("TodoPluginTest passed");
    }
}