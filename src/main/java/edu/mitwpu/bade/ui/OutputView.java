package edu.mitwpu.bade.ui;

import edu.mitwpu.bade.app.AppState;
import edu.mitwpu.bade.app.OutputBuffer;
import javafx.application.Platform;
import javafx.collections.ListChangeListener;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuItem;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;

/** Program output and debugger messages; keeps the last {@value OutputBuffer#MAX_LINES} lines. */
final class OutputView extends ListView<String> {
    private boolean scrollPending;

    OutputView(AppState state) {
        super(state.output.lines());
        getStyleClass().add("mono");
        setPlaceholder(new Label("Program output appears here"));
        state.output.lines().addListener((ListChangeListener<String>) c -> {
            if (!scrollPending) {
                scrollPending = true;
                Platform.runLater(() -> {
                    scrollPending = false;
                    if (!getItems().isEmpty()) {
                        scrollTo(getItems().size() - 1);
                    }
                });
            }
        });
        MenuItem copy = new MenuItem("Copy all");
        copy.setOnAction(e -> {
            ClipboardContent cc = new ClipboardContent();
            cc.putString(state.output.text());
            Clipboard.getSystemClipboard().setContent(cc);
        });
        MenuItem clear = new MenuItem("Clear");
        clear.setOnAction(e -> state.output.clear());
        setContextMenu(new ContextMenu(copy, clear));
    }
}
