package edu.mitwpu.bade.ui;

import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextInputDialog;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.stage.Window;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;

/** The app's dialogs. Call on the JavaFX thread. */
public final class Dialogs {
    private static final Logger LOG = Logger.getLogger(Dialogs.class.getName());
    private static Window owner;
    private static int open;

    private Dialogs() {}

    /**
     * Some Linux window managers (seen under XWayland) give dialogs a 200x200 window, cutting off
     * the text and buttons. A minimum size from the content prevents that.
     */
    private static void sized(javafx.scene.control.Dialog<?> d) {
        d.getDialogPane().setMinWidth(420);
        d.getDialogPane().setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        d.setResizable(true);
        d.setOnShown(e -> {
            Window w = d.getDialogPane().getScene().getWindow();
            if (w instanceof javafx.stage.Stage st) {
                st.setMinWidth(440);
                st.setMinHeight(180);
            }
            w.sizeToScene();
        });
    }

    static void setOwner(Window w) {
        owner = w;
    }

    /** Short message, with the stack trace in an expandable "details" area when there is one. */
    public static void showError(String title, String message, Throwable error) {
        if (open >= 3) {
            LOG.warning("Too many error dialogs open; not showing: " + title + ": " + message);
            return;
        }
        try {
            Alert a = new Alert(Alert.AlertType.ERROR, "", ButtonType.OK);
            a.initOwner(owner);
            sized(a);
            a.setTitle("BADE: " + title);
            a.setHeaderText(title);
            Label content = new Label(message == null ? "" : message);
            content.setWrapText(true);
            content.setMaxWidth(560);
            a.getDialogPane().setContent(content);
            if (error != null) {
                StringWriter sw = new StringWriter();
                error.printStackTrace(new PrintWriter(sw));
                TextArea details = new TextArea(sw.toString());
                details.setEditable(false);
                details.setWrapText(false);
                details.getStyleClass().add("mono");
                details.setPrefRowCount(14);
                GridPane.setVgrow(details, Priority.ALWAYS);
                GridPane.setHgrow(details, Priority.ALWAYS);
                GridPane box = new GridPane();
                box.add(new Label("Details:"), 0, 0);
                box.add(details, 0, 1);
                a.getDialogPane().setExpandableContent(box);
            }
            a.setResizable(true);
            open++;
            try {
                a.showAndWait();
            } finally {
                open--;
            }
        } catch (RuntimeException e) {
            LOG.log(Level.SEVERE, "Could not show an error dialog for: " + message, e);
        }
    }

    public static boolean confirm(String title, String question) {
        Alert a = new Alert(Alert.AlertType.CONFIRMATION, question, ButtonType.YES, ButtonType.NO);
        a.initOwner(owner);
        sized(a);
        a.setTitle("BADE");
        a.setHeaderText(title);
        return a.showAndWait().filter(b -> b == ButtonType.YES).isPresent();
    }

    public static void warn(String title, String message) {
        Alert a = new Alert(Alert.AlertType.WARNING, message, ButtonType.OK);
        a.initOwner(owner);
        sized(a);
        a.setTitle("BADE");
        a.setHeaderText(title);
        a.showAndWait();
    }

    public static void info(String title, String message) {
        Alert a = new Alert(Alert.AlertType.INFORMATION, message, ButtonType.OK);
        a.initOwner(owner);
        sized(a);
        a.setTitle("BADE");
        a.setHeaderText(title);
        a.showAndWait();
    }

    public static Optional<String> ask(String title, String prompt, String initial) {
        TextInputDialog d = new TextInputDialog(initial);
        d.initOwner(owner);
        sized(d);
        d.setTitle("BADE");
        d.setHeaderText(title);
        d.setContentText(prompt);
        return d.showAndWait().map(String::trim).filter(s -> !s.isEmpty());
    }
}
