package edu.mitwpu.bade.app;

import edu.mitwpu.bade.ui.Dialogs;
import edu.mitwpu.bade.ui.MainWindow;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.stage.Stage;

import java.nio.file.Path;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/** JavaFX application: wires the modules, the controller and the main window. */
public final class BadeApp extends Application {
    private static final Logger LOG = Logger.getLogger(BadeApp.class.getName());

    private AppController controller;
    private boolean showingUncaught;

    @Override
    public void start(Stage stage) {
        LogSetup.init();
        Modules modules = Modules.fromSystemProperties();
        LOG.info("BADE starting" + (modules.label().isEmpty() ? "" : " with " + modules.label()));
        Thread.setDefaultUncaughtExceptionHandler(this::uncaught);

        AppState state = new AppState();
        FxBackground bg = new FxBackground();
        controller = new AppController(state, modules, Platform::runLater, bg, Dialogs::showError);
        MainWindow window = new MainWindow(stage, state, controller, bg);
        window.show();
        if (!modules.label().isEmpty()) {
            state.status.set("Running with " + modules.label() + " (-D" + Modules.STUBS_PROPERTY + "=true)");
        }
        controller.checkDebugger();

        stage.setOnCloseRequest(e -> shutdown());
        List<String> args = getParameters().getRaw();
        if (!args.isEmpty()) {
            window.openAtStartup(Path.of(args.get(0)));
        }
    }

    @Override
    public void stop() {
        shutdown();
    }

    private void shutdown() {
        AppController c = controller;
        controller = null;
        if (c != null) {
            LOG.info("BADE shutting down");
            try {
                c.shutdown();
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Error during shutdown", e);
            }
        }
    }

    /** Exceptions escaping a listener or a thread: log, show, and keep the app running. */
    private void uncaught(Thread t, Throwable e) {
        LOG.log(Level.SEVERE, "Uncaught exception in thread " + t.getName(), e);
        Runnable show = () -> {
            if (showingUncaught) {
                return;
            }
            showingUncaught = true;
            try {
                Dialogs.showError("Unexpected error", "Something went wrong: " + AppController.message(e)
                        + "\nThe application keeps running; details are in ~/.bade/logs/bade.log.", e);
            } finally {
                showingUncaught = false;
            }
        };
        try {
            if (Platform.isFxApplicationThread()) {
                show.run();
            } else {
                Platform.runLater(show);
            }
        } catch (RuntimeException ex) {
            LOG.log(Level.SEVERE, "Could not report an uncaught exception", ex);
        }
    }
}
