package edu.mitwpu.bade.app;

import javafx.application.Platform;
import javafx.beans.property.ReadOnlyIntegerProperty;
import javafx.beans.property.ReadOnlyIntegerWrapper;
import javafx.concurrent.Task;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** {@link Background} with JavaFX tasks on one shared pool of daemon threads. */
public final class FxBackground implements Background {
    private static final Logger LOG = Logger.getLogger(FxBackground.class.getName());

    private final ExecutorService executor;
    private final ReadOnlyIntegerWrapper active = new ReadOnlyIntegerWrapper(0);

    public FxBackground() {
        AtomicInteger n = new AtomicInteger();
        int threads = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors()));
        executor = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "bade-worker-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    /** Number of jobs running or queued; the UI shows a progress indicator while it is above 0. */
    public ReadOnlyIntegerProperty activeProperty() {
        return active.getReadOnlyProperty();
    }

    @Override
    public <T> void submit(String name, Callable<T> work, Consumer<? super T> onSuccess, Consumer<Throwable> onFailure) {
        Task<T> task = new Task<>() {
            @Override
            protected T call() throws Exception {
                return work.call();
            }
        };
        task.setOnSucceeded(e -> {
            active.set(active.get() - 1);
            onSuccess.accept(task.getValue());
        });
        task.setOnFailed(e -> {
            active.set(active.get() - 1);
            Throwable t = task.getException();
            LOG.log(Level.FINE, "Background job '" + name + "' failed", t);
            onFailure.accept(t);
        });
        task.setOnCancelled(e -> active.set(active.get() - 1));
        onFx(() -> active.set(active.get() + 1));
        try {
            executor.execute(task);
        } catch (RejectedExecutionException e) {
            onFx(() -> active.set(active.get() - 1));
            LOG.fine("Rejected job '" + name + "' during shutdown");
        }
    }

    /** Jobs may be submitted from any thread; the counter is only touched on the UI thread. */
    private static void onFx(Runnable r) {
        if (Platform.isFxApplicationThread()) {
            r.run();
        } else {
            Platform.runLater(r);
        }
    }

    @Override
    public void shutdown() {
        executor.shutdownNow();
        try {
            executor.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
