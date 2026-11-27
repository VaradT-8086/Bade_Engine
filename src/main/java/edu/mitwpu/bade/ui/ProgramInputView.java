package edu.mitwpu.bade.ui;

import edu.mitwpu.bade.app.AppState;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;

/**
 * "Program input": text the program reads as stdin on the next Run. The controller writes it to a
 * temp file; empty means /dev/null, so programs that read input get EOF instead of waiting.
 */
final class ProgramInputView extends BorderPane {
    ProgramInputView(AppState state) {
        TextArea text = new TextArea();
        text.getStyleClass().add("mono");
        text.setPromptText("Type the program's input here, for example:\n42");
        text.textProperty().bindBidirectional(state.programInput);

        Label hint = new Label("Used as the program's standard input on the next Run. Empty = no input (/dev/null).");
        hint.setWrapText(true);
        Button clear = new Button("Clear");
        clear.setOnAction(e -> text.clear());
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox bar = new HBox(8, hint, gap, clear);
        bar.setPadding(new Insets(4));
        setTop(bar);
        setCenter(text);
    }
}
