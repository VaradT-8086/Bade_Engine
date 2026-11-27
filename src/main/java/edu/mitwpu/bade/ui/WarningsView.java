package edu.mitwpu.bade.ui;

import edu.mitwpu.bade.app.AppState;
import javafx.collections.FXCollections;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;

/** Non-fatal problems found while parsing the file. */
final class WarningsView extends ListView<String> {
    WarningsView(AppState state) {
        setPlaceholder(new Label("No warnings"));
        setCellFactory(v -> new ListCell<>() {
            @Override
            protected void updateItem(String s, boolean empty) {
                super.updateItem(s, empty);
                setText(empty ? null : s);
                setWrapText(true);
                setPrefWidth(0);
            }
        });
        state.binary.addListener((o, a, b) -> setItems(b == null ? FXCollections.observableArrayList()
                : FXCollections.observableArrayList(b.warnings())));
    }
}
