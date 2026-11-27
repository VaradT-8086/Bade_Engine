package edu.mitwpu.bade.debug;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.fail;

/** Collects debug events for tests and waits for specific ones. */
final class EventRecorder implements Consumer<DebugEvent> {
    record Timed(long nanos, DebugEvent event) {}

    private final BlockingQueue<DebugEvent> queue = new LinkedBlockingQueue<>();
    private final List<Timed> all = new ArrayList<>();
    private final StringBuilder output = new StringBuilder();

    @Override
    public void accept(DebugEvent e) {
        synchronized (this) {
            all.add(new Timed(System.nanoTime(), e));
            if (e instanceof DebugEvent.Output o) {
                output.append(o.text());
            }
        }
        queue.add(e);
    }

    <T extends DebugEvent> T await(Class<T> type, Duration timeout) {
        return await(type, x -> true, timeout);
    }

    /** Waits for the next event of this type matching the predicate; earlier events are consumed. */
    <T extends DebugEvent> T await(Class<T> type, Predicate<T> match, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            long left = deadline - System.nanoTime();
            DebugEvent e = null;
            try {
                e = left > 0 ? queue.poll(left, TimeUnit.NANOSECONDS) : null;
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            if (e == null) {
                fail("No " + type.getSimpleName() + " within " + timeout + ". Events: " + events()
                        + "\nOutput: " + output());
            }
            if (type.isInstance(e) && match.test(type.cast(e))) {
                return type.cast(e);
            }
        }
    }

    synchronized String output() {
        return output.toString();
    }

    synchronized List<Timed> timed() {
        return List.copyOf(all);
    }

    synchronized List<DebugEvent> events() {
        return all.stream().map(Timed::event).filter(e -> !(e instanceof DebugEvent.Output)).toList();
    }
}
