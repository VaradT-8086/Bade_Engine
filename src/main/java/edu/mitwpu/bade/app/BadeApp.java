package edu.mitwpu.bade.app;

import javafx.application.Application;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;

import java.util.logging.Logger;

/** JavaFX application. The full main window arrives in Phase 6. */
public final class BadeApp extends Application {
    private static final Logger LOG = Logger.getLogger(BadeApp.class.getName());

    @Override
    public void start(Stage stage) {
        LogSetup.init();
        LOG.info("BADE starting");
        stage.setTitle("BADE");
        stage.setScene(new Scene(new StackPane(new Label("BADE: Binary Analysis and Debugging Environment")), 900, 600));
        stage.show();
    }
}
