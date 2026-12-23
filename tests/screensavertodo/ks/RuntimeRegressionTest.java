// SPDX-License-Identifier: Apache-2.0
package screensavertodo.ks;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import me.jxl.kiosk.plugins.PluginHost;

/** Deterministic production-mode controller tests; no sleeps, network or Android views. */
public final class RuntimeRegressionTest {
    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    private static Object field(Object owner, String name) {
        try {
            Field f = owner.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(owner);
        } catch (ReflectiveOperationException ex) { throw new AssertionError(ex); }
    }

    private static final class Job implements Comparable<Job> {
        final long at, sequence;
        final Runnable task;
        Job(long at, long sequence, Runnable task) { this.at = at; this.sequence = sequence; this.task = task; }
        @Override public int compareTo(Job other) {
            int time = Long.compare(at, other.at);
            return time != 0 ? time : Long.compare(sequence, other.sequence);
        }
    }

    private static final class Timer implements TodoPlugin.PollTimer {
        long elapsed, sequence;
        ZonedDateTime origin = ZonedDateTime.parse("2026-12-01T23:59:30Z");
        final PriorityQueue<Job> jobs = new PriorityQueue<>();
        @Override public void schedule(Runnable task, long delay) {
            check(delay > 0, "all work has a positive bounded delay");
            jobs.add(new Job(elapsed + delay, sequence++, task));
        }
        @Override public void cancel(Runnable task) { jobs.removeIf(job -> job.task == task); }
        @Override public long monotonicMillis() { return elapsed; }
        @Override public ZonedDateTime now() { return origin.plusNanos(elapsed * 1_000_000L); }
        void advance(long until) {
            check(until >= elapsed, "virtual monotonic time only advances");
            int steps = 0;
            while (!jobs.isEmpty() && jobs.peek().at <= until) {
                check(++steps < 10_000, "timer callbacks must not spin");
                Job next = jobs.remove();
                elapsed = next.at;
                next.task.run();
            }
            elapsed = until;
        }
        List<Runnable> tasks() {
            List<Runnable> result = new ArrayList<>();
            for (Job job : jobs) result.add(job.task);
            return result;
        }
    }

    private static final class Host implements InvocationHandler {
        final Timer timer;
        final Map<String, String> subscriptions = new LinkedHashMap<>();
        final List<String> statuses = new ArrayList<>(), errors = new ArrayList<>(), logs = new ArrayList<>();
        final List<Long> readTimes = new ArrayList<>(), showTimes = new ArrayList<>();
        final Deque<Long> overlayWindow = new ArrayDeque<>();
        final List<Runnable> heldReads = new ArrayList<>();
        int reads, shows, attempts, rateRejects, forcedFailures, readFailures, pending, maxPending;
        boolean holdReads, revoked;
        String title = "version-0", due = "";
        Host(Timer timer) { this.timer = timer; }
        PluginHost proxy() {
            return (PluginHost) Proxy.newProxyInstance(PluginHost.class.getClassLoader(),
                new Class<?>[] {PluginHost.class}, this);
        }
        void callback(PluginHost.CommandCallback callback, Object response, boolean hold) {
            callback(callback, response, hold, true);
        }
        void callback(PluginHost.CommandCallback callback, Object response, boolean hold, boolean ok) {
            pending++;
            maxPending = Math.max(maxPending, pending);
            Runnable answer = () -> { pending--; callback.onResult(ok, response, ok ? null : "simulated read failure"); };
            if (hold) heldReads.add(answer);
            else timer.schedule(answer, 1);
        }
        @Override public Object invoke(Object proxy, Method method, Object[] args) {
            check(!revoked, "no host call after stop/revocation: " + method.getName());
            switch (method.getName()) {
                case "executeCommand":
                    callback((PluginHost.CommandCallback) args[2],
                        "isScreensaverActive".equals(args[0]) ? Boolean.FALSE : Map.of(), false);
                    break;
                case "haCall":
                    reads++;
                    readTimes.add(timer.elapsed);
                    Map<?, ?> target = (Map<?, ?>) ((Map<?, ?>) args[0]).get("target");
                    String id = (String) target.get("entity_id");
                    Object response = Map.of("response", Map.of(id, Map.of("items", List.of(
                        Map.of("summary", title, "status", "needs_action", "due", due)))));
                    boolean ok = readFailures == 0;
                    if (readFailures > 0) readFailures--;
                    callback((PluginHost.CommandCallback) args[1], response, holdReads, ok);
                    break;
                case "haSubscribe":
                    subscriptions.put((String) args[0], (String) ((Map<?, ?>) args[1]).get("entity_id"));
                    callback((PluginHost.CommandCallback) args[2], null, false);
                    break;
                case "haUnsubscribe": subscriptions.remove(args[0]); break;
                case "showOverlay":
                    attempts++;
                    if (forcedFailures > 0) {
                        forcedFailures--;
                        throw new IllegalStateException("simulated transient overlay failure");
                    }
                    while (!overlayWindow.isEmpty() && timer.elapsed - overlayWindow.peekFirst() >= 1_000) overlayWindow.removeFirst();
                    if (overlayWindow.size() >= 8) {
                        rateRejects++;
                        throw new IllegalStateException("At most eight overlay changes per second are supported");
                    }
                    overlayWindow.addLast(timer.elapsed);
                    showTimes.add(timer.elapsed);
                    shows++;
                    break;
                case "status":
                    statuses.add((String) args[0]);
                    if (Boolean.TRUE.equals(args[1])) errors.add((String) args[0]);
                    break;
                case "log": logs.add((String) args[0]); break;
                default: break;
            }
            return null;
        }
        String key() { return subscriptions.keySet().iterator().next(); }
    }

    private static Map<String, Object> config(int count) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < count; i++) rows.add(Map.of("entity", "todo.list" + i));
        return Map.of("lists", rows, "days", 1);
    }

    private static String shownTitle(TodoPlugin plugin) {
        Object shown = field(plugin, "shown");
        if (shown == null) return "";
        List<?> tasks = (List<?>) field(shown, "tasks");
        return tasks.isEmpty() ? "" : ((TodoPlugin.Task) tasks.get(0)).title;
    }

    private static void stop(TodoPlugin plugin, Host host, Timer timer) {
        List<Runnable> stale = timer.tasks();
        host.revoked = true;
        plugin.stop();
        check(timer.jobs.isEmpty(), "stop cancels every controller timer");
        for (Runnable task : stale) task.run();
        check(timer.jobs.isEmpty(), "stale canceled tasks do not restart work");
    }

    private static void testHiddenMidnight() {
        Timer timer = new Timer();
        Host host = new Host(timer);
        host.due = "2026-12-02";
        TodoPlugin plugin = new TodoPlugin(timer);
        plugin.start(host.proxy(), config(1));
        plugin.execute("preview", Map.of());
        timer.advance(200);
        check(host.reads == 1 && host.shows == 0, "tomorrow's task starts hidden");
        check(timer.jobs.size() == 1, "hidden healthy live-only source retains its local clock timer");
        timer.advance(60_100);
        check(host.shows == 1 && shownTitle(plugin).equals("version-0"), "midnight reveals cached task without a source event");
        check(host.reads == 1, "healthy subscription needs no minute HA polling");
        stop(plugin, host, timer);
    }

    private static void testOverlayBurstAndTrailingUpdate() {
        Timer timer = new Timer();
        Host host = new Host(timer);
        TodoPlugin plugin = new TodoPlugin(timer);
        plugin.start(host.proxy(), config(1));
        plugin.execute("preview", Map.of());
        timer.advance(200);
        for (int i = 1; i <= 30; i++) {
            host.title = "version-" + i;
            plugin.onEvent("ks.ha.subscription." + host.key(), Map.of("type", "event"));
            timer.advance(timer.elapsed + 80);
        }
        timer.advance(timer.elapsed + 2_000);
        check(host.rateRejects == 0, "burst stays below independent overlay rate budget");
        check(shownTitle(plugin).equals("version-30"), "last state is published after source goes quiet");
        for (int i = 1; i < host.showTimes.size(); i++) {
            check(host.showTimes.get(i) - host.showTimes.get(i - 1) >= 200, "publications have spacing headroom");
        }
        check(timer.jobs.size() == 1, "only the local clock remains after the trailing update");
        stop(plugin, host, timer);
    }

    private static void testOverlayRetryAndProductionDiagnostics() {
        TodoPlugin production = new TodoPlugin();
        check(Boolean.TRUE.equals(field(production, "sendStatus")) && field(production, "requests") != null,
            "public no-argument entry point enables status and request pacing");
        Timer timer = new Timer();
        Host host = new Host(timer);
        host.forcedFailures = 1;
        TodoPlugin plugin = new TodoPlugin(timer);
        plugin.start(host.proxy(), config(1));
        plugin.execute("preview", Map.of());
        timer.advance(200);
        check(host.attempts == 1 && host.shows == 0, "transient failure leaves publication uncommitted");
        check(host.errors.stream().anyMatch(s -> s.contains("Could not show card")), "overlay error reaches production status");
        check(host.logs.stream().anyMatch(s -> s.contains("simulated transient")), "overlay error is logged");
        host.title = "newest-after-rejection";
        plugin.onEvent("ks.ha.subscription." + host.key(), Map.of("type", "event"));
        timer.advance(2_000);
        check(host.shows == 1 && shownTitle(plugin).equals(host.title), "retry uses latest batch rather than rejected snapshot");
        check(host.attempts == 2, "one bounded trailing retry");
        stop(plugin, host, timer);

        timer = new Timer();
        host = new Host(timer);
        host.forcedFailures = 100;
        plugin = new TodoPlugin(timer);
        plugin.start(host.proxy(), config(1));
        plugin.execute("preview", Map.of());
        timer.advance(10_000);
        check(host.attempts == 4, "persistent failures back off rather than spin");
        check(host.errors.size() == 1 && host.logs.size() == 1, "identical persistent error is not spammed");
        Runnable staleRetry = (Runnable) field(plugin, "renderTick");
        plugin.configure(config(0));
        staleRetry.run();
        check(field(plugin, "shown") == null && host.attempts == 4, "reconfigure cancels stale failed publication");
        stop(plugin, host, timer);
    }

    private static void testRapidReconfiguration() {
        Timer timer = new Timer();
        Host host = new Host(timer);
        TodoPlugin plugin = new TodoPlugin(timer);
        plugin.start(host.proxy(), config(6));
        plugin.execute("preview", Map.of());
        timer.advance(3_000);
        int before = host.reads;
        for (int i = 0; i < 20; i++) {
            Map<String, Object> settings = new LinkedHashMap<>(config(6));
            settings.put("scale", 60 + (i % 15) * 10);
            plugin.configure(settings);
        }
        Deque<?> queue = (Deque<?>) field(field(plugin, "requests"), "queue");
        check(queue.size() <= 7, "only the newest read/subscription configuration remains queued");
        timer.advance(3_100);
        check(host.reads == before + 1, "newest configuration starts within one dispatch interval");
        timer.advance(5_000);
        check(host.reads == before + 6 && host.maxPending <= 6, "current configuration completes with pending headroom");
        stop(plugin, host, timer);
    }

    private static void testPruningPreservesPendingAndRejectsStaleTick() {
        Timer timer = new Timer();
        HaRequests queue = new HaRequests(timer, new Object());
        List<Runnable> replies = new ArrayList<>();
        for (int i = 0; i < 7; i++) queue.submit(replies::add);
        timer.advance(1_000);
        check(replies.size() == 6, "six requests genuinely pending");
        queue.discardQueued();
        queue.submit(replies::add);
        timer.advance(1_100);
        check(replies.size() == 6, "prune must not forget in-flight requests");
        replies.get(0).run();
        Runnable stale = timer.jobs.peek().task;
        queue.discardQueued();
        queue.submit(replies::add);
        stale.run();
        check(replies.size() == 6, "canceled tick cannot dispatch a new generation's queued item");
        timer.advance(1_200);
        check(replies.size() == 7, "real completion frees one pending slot after pruning");
        replies.get(0).run();
        check(((Integer) field(queue, "pending")) == 6, "duplicate completion cannot undercount pending");
        queue.clear();
    }

    private static void testOldInflightReplyCannotUnlockNewBatch() {
        Timer timer = new Timer();
        Host host = new Host(timer);
        host.holdReads = true;
        TodoPlugin plugin = new TodoPlugin(timer);
        plugin.start(host.proxy(), config(1));
        plugin.execute("preview", Map.of());
        timer.advance(200);
        plugin.configure(config(1));
        host.title = "current";
        timer.advance(400);
        check(host.reads == 2, "replacement can queue while old read is still in flight");
        host.heldReads.get(0).run();
        plugin.onEvent("ks.ha.subscription." + host.key(), Map.of("type", "event"));
        timer.advance(600);
        check(host.reads == 2, "old reply cannot mark current batch idle and start duplicate read");
        host.holdReads = false;
        host.heldReads.get(1).run();
        timer.advance(1_000);
        check(host.reads == 3 && shownTitle(plugin).equals("current"), "one coalesced refresh follows current result");
        stop(plugin, host, timer);
    }

    private static void testDisconnectWarningAndFallback() {
        Timer timer = new Timer();
        Host host = new Host(timer);
        TodoPlugin plugin = new TodoPlugin(timer);
        plugin.start(host.proxy(), config(1));
        plugin.execute("preview", Map.of());
        timer.advance(200);
        String event = "ks.ha.subscription." + host.key();
        plugin.onEvent(event, Map.of("type", "disconnected"));
        timer.advance(500);
        check(!((String) field(plugin, "shownWarning")).isEmpty(), "live failures also reach the card warning");
        check(!host.errors.isEmpty() && !host.logs.isEmpty(), "connection failures are diagnosable");
        timer.advance(60_500);
        check(host.reads == 2, "disconnected subscription falls back even while its key is retained for reconnect");
        plugin.onEvent(event, Map.of("type", "resubscribed"));
        timer.advance(61_000);
        check(((String) field(plugin, "shownWarning")).isEmpty(), "reconnected source clears visible warning");
        int reads = host.reads;
        timer.advance(121_000);
        check(host.reads == reads, "healthy reconnect returns to local reevaluation without HA polling");
        stop(plugin, host, timer);
    }

    private static void testReadFailureRecoversWithHealthySubscription() {
        Timer timer = new Timer();
        Host host = new Host(timer);
        host.readFailures = 1;
        TodoPlugin plugin = new TodoPlugin(timer);
        plugin.start(host.proxy(), config(1));
        plugin.execute("preview", Map.of());
        timer.advance(200);
        check(host.reads == 1 && host.subscriptions.size() == 1 && shownTitle(plugin).isEmpty(),
            "initial read fails while live subscription succeeds");
        check(!((String) field(plugin, "shownWarning")).isEmpty(), "initial read failure is visible");
        timer.advance(61_000);
        check(host.reads == 2 && shownTitle(plugin).equals("version-0"),
            "failed seed read retries without any subscription event");
        check(((String) field(plugin, "shownWarning")).isEmpty(), "successful retry clears read warning");
        timer.advance(121_000);
        check(host.reads == 2, "healthy successful read ends fallback HA polling");

        host.title = "updated-after-read-failure";
        host.readFailures = 1;
        plugin.onEvent("ks.ha.subscription." + host.key(), Map.of("type", "event"));
        timer.advance(122_000);
        check(host.reads == 3 && shownTitle(plugin).equals("version-0"),
            "failed later refresh retains last successful snapshot");
        timer.advance(181_000);
        check(host.reads == 4 && shownTitle(plugin).equals(host.title),
            "later read failure also recovers after source goes quiet");
        check(((String) field(plugin, "shownWarning")).isEmpty(), "later recovery clears warning");
        timer.advance(241_000);
        check(host.reads == 4, "recovered live-only source stops extra HA reads again");
        stop(plugin, host, timer);
    }

    private static void testStatusBroadcastsDoNotInterruptScreensaver() {
        Timer timer = new Timer();
        Host host = new Host(timer);
        TodoPlugin plugin = new TodoPlugin(timer);
        plugin.start(host.proxy(), config(1));
        check(host.statuses.isEmpty(), "startup defers broadcasts until screen state is known");
        timer.advance(200);
        check(!host.statuses.isEmpty(), "initial inactive read releases ready status");
        int published = host.statuses.size();
        plugin.onEvent("ks.screensaver.state", Map.of("active", true));
        timer.advance(500);
        check(host.shows == 1 && host.statuses.size() == published,
            "rendering on a screensaver does not broadcast player-breaking host status");
        host.readFailures = 1;
        plugin.onEvent("ks.ha.subscription." + host.key(), Map.of("type", "event"));
        timer.advance(1_000);
        check(host.statuses.size() == published && !host.logs.isEmpty(),
            "active-screen errors stay logged without status broadcasts");
        check(!((String) field(plugin, "shownWarning")).isEmpty(), "read error still appears on active card");
        plugin.onEvent("ks.screensaver.appearance", Map.of("nowPlaying", true, "nowPlayingShared", true));
        plugin.onEvent("ks.screensaver.state", Map.of("active", false));
        check(host.statuses.size() == published, "player state independently keeps broadcasts deferred");
        plugin.execute("preview", Map.of());
        timer.advance(1_500);
        check(host.statuses.size() == published, "preview does not bypass the active player status guard");
        plugin.onEvent("ks.screensaver.appearance", Map.of("nowPlaying", false));
        check(host.statuses.size() == published + 1
                && host.statuses.get(host.statuses.size() - 1).contains("Visible items"),
            "latest status is flushed once player and screensaver are gone");
        stop(plugin, host, timer);
    }

    public static void main(String[] args) {
        testHiddenMidnight();
        testOverlayBurstAndTrailingUpdate();
        testOverlayRetryAndProductionDiagnostics();
        testRapidReconfiguration();
        testPruningPreservesPendingAndRejectsStaleTick();
        testOldInflightReplyCannotUnlockNewBatch();
        testDisconnectWarningAndFallback();
        testReadFailureRecoversWithHealthySubscription();
        testStatusBroadcastsDoNotInterruptScreensaver();
        System.out.println("RuntimeRegressionTest passed");
    }
}
