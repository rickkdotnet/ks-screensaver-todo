package screensavertodo.ks;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Consumer;

/** Called under the controller lock. Leave headroom under KS's 20/s and eight pending limits. */
final class HaRequests {
    private static final int MAX_PENDING = 6;
    private static final long SPACING_MS = 75;
    private final TodoPlugin.PollTimer timer;
    private final Object lock;
    private final Deque<Consumer<Runnable>> queue = new ArrayDeque<>();
    private Runnable tick;
    private int pending, generation;

    HaRequests(TodoPlugin.PollTimer timer, Object lock) {
        this.timer = timer;
        this.lock = lock;
    }

    void submit(Consumer<Runnable> request) {
        queue.addLast(request);
        schedule();
    }

    void clear() {
        generation++;
        if (tick != null) timer.cancel(tick);
        tick = null;
        queue.clear();
        pending = 0;
    }

    private void schedule() {
        if (tick != null || pending >= MAX_PENDING || queue.isEmpty()) return;
        final int epoch = generation;
        tick = () -> {
            synchronized (lock) {
                if (epoch != generation) return;
                tick = null;
                Consumer<Runnable> next = queue.removeFirst();
                pending++;
                next.accept(new Runnable() {
                    private boolean finished;
                    @Override public void run() {
                        if (finished || epoch != generation) return;
                        finished = true;
                        pending--;
                        schedule();
                    }
                });
                schedule();
            }
        };
        timer.schedule(tick, SPACING_MS);
    }
}