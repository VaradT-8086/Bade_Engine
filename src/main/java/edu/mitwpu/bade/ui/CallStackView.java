package edu.mitwpu.bade.ui;

import edu.mitwpu.bade.app.AppController;
import edu.mitwpu.bade.app.AppState;
import edu.mitwpu.bade.app.FrameRow;
import javafx.css.PseudoClass;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.layout.BorderPane;

/** The call stack at the last stop. Clicking a frame goes to its address. */
final class CallStackView extends BorderPane {
    private static final PseudoClass OUTSIDE = PseudoClass.getPseudoClass("outside");

    CallStackView(AppState state, AppController controller) {
        ListView<FrameRow> list = new ListView<>(state.frames);
        list.getStyleClass().add("mono");
        list.setPlaceholder(new Label("The call stack appears when the program is paused"));
        list.setCellFactory(v -> new ListCell<>() {
            @Override
            protected void updateItem(FrameRow f, boolean empty) {
                super.updateItem(f, empty);
                setText(empty || f == null ? null : f.describe());
                pseudoClassStateChanged(OUTSIDE, !empty && f != null && !f.insideBinary());
            }
        });
        list.setOnMouseClicked(e -> {
            FrameRow f = list.getSelectionModel().getSelectedItem();
            if (f == null) {
                return;
            }
            if (f.insideBinary()) {
                controller.goTo(f.staticAddress());
            } else {
                state.status.set("Frame #" + f.level() + " (" + f.function() + ") is outside the binary");
            }
        });
        Label truncated = new Label();
        truncated.getStyleClass().add("notice");
        truncated.textProperty().bind(javafx.beans.binding.Bindings.when(state.stackTruncated)
                .then("Showing the first " + AppController.MAX_FRAMES + " frames; the stack is deeper")
                .otherwise(""));
        truncated.visibleProperty().bind(state.stackTruncated);
        truncated.managedProperty().bind(state.stackTruncated);
        setCenter(list);
        setBottom(truncated);
    }
}
