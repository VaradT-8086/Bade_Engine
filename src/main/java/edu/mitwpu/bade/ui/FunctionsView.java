package edu.mitwpu.bade.ui;

import edu.mitwpu.bade.app.AppController;
import edu.mitwpu.bade.app.AppState;
import edu.mitwpu.bade.app.Hex;
import edu.mitwpu.bade.binary.Symbol;
import javafx.collections.FXCollections;
import javafx.collections.transformation.FilteredList;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;

import java.util.Locale;

/** Functions of the open file, with a filter box. The list is virtualized. */
final class FunctionsView extends BorderPane {
    private final TextField filter = new TextField();
    private final ListView<Symbol> list = new ListView<>();
    private FilteredList<Symbol> items = new FilteredList<>(FXCollections.observableArrayList());

    FunctionsView(AppState state, AppController controller) {
        filter.setPromptText("Filter by name or address");
        list.getStyleClass().add("mono");
        list.setPlaceholder(new Label("No functions"));
        list.setCellFactory(v -> new ListCell<>() {
            @Override
            protected void updateItem(Symbol s, boolean empty) {
                super.updateItem(s, empty);
                setText(empty || s == null ? null : String.format("%-10s %s", Hex.addr(s.address()), s.name()));
            }
        });
        setTop(filter);
        setCenter(list);

        state.binary.addListener((o, a, b) -> {
            items = new FilteredList<>(b == null ? FXCollections.observableArrayList()
                    : FXCollections.observableArrayList(b.functions()));
            list.setItems(items);
            applyFilter();
        });
        filter.textProperty().addListener((o, a, b) -> applyFilter());

        list.setOnMouseClicked(e -> {
            Symbol s = list.getSelectionModel().getSelectedItem();
            if (s != null && e.getButton() == MouseButton.PRIMARY) {
                controller.goTo(s.address());
            }
        });
        list.setOnKeyPressed(e -> {
            Symbol s = list.getSelectionModel().getSelectedItem();
            if (s != null && e.getCode() == KeyCode.ENTER) {
                controller.goTo(s.address());
            }
        });
        MenuItem go = new MenuItem("Go to");
        go.setOnAction(e -> selected().ifPresent(s -> controller.goTo(s.address())));
        MenuItem bp = new MenuItem("Toggle breakpoint");
        bp.setOnAction(e -> selected().ifPresent(s -> controller.toggleBreakpoint(s.address())));
        list.setContextMenu(new ContextMenu(go, bp));
    }

    private java.util.Optional<Symbol> selected() {
        return java.util.Optional.ofNullable(list.getSelectionModel().getSelectedItem());
    }

    private void applyFilter() {
        String f = filter.getText() == null ? "" : filter.getText().trim().toLowerCase(Locale.ROOT);
        items.setPredicate(f.isEmpty() ? null
                : s -> s.name().toLowerCase(Locale.ROOT).contains(f) || Hex.addr(s.address()).contains(f)
                        || s.aliases().stream().anyMatch(a -> a.toLowerCase(Locale.ROOT).contains(f)));
    }
}
