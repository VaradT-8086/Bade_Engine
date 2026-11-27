package edu.mitwpu.bade.app;

import java.util.concurrent.Callable;
import java.util.function.Consumer;

/**
 * Runs work off the UI thread. {@code onSuccess} and {@code onFailure} run on the UI thread.
 * The production implementation ({@link FxBackground}) wraps each job in a
 * {@code javafx.concurrent.Task} on one shared executor; tests use a synchronous one.
 */
public interface Background {
    <T> void submit(String name, Callable<T> work, Consumer<? super T> onSuccess, Consumer<Throwable> onFailure);

    /** Stops accepting work and interrupts running jobs. */
    void shutdown();
}
