package edu.mitwpu.bade.ui;

import edu.mitwpu.bade.app.AppController;
import edu.mitwpu.bade.app.AppState;
import edu.mitwpu.bade.app.RegisterRow;
import javafx.beans.property.SimpleStringProperty;
import javafx.css.PseudoClass;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;

/** Register values at the last stop; values that changed since the previous stop are highlighted. */
final class RegistersView extends TableView<RegisterRow> {
    private static final PseudoClass CHANGED = PseudoClass.getPseudoClass("changed");

    RegistersView(AppState state, AppController controller) {
        super(state.registers);
        getStyleClass().add("mono");
        setPlaceholder(new Label("Registers appear when the program is paused"));
        TableColumn<RegisterRow, String> name = new TableColumn<>("Register");
        name.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().name()));
        name.setPrefWidth(70);
        name.setSortable(false);
        TableColumn<RegisterRow, String> value = new TableColumn<>("Value");
        value.setCellValueFactory(d -> new SimpleStringProperty(String.format("0x%016x", d.getValue().value())));
        value.setPrefWidth(160);
        value.setSortable(false);
        TableColumn<RegisterRow, String> dec = new TableColumn<>("Decimal");
        dec.setCellValueFactory(d -> new SimpleStringProperty(Long.toString(d.getValue().value())));
        dec.setPrefWidth(140);
        dec.setSortable(false);
        getColumns().add(name);
        getColumns().add(value);
        getColumns().add(dec);
        setRowFactory(t -> new TableRow<>() {
            @Override
            protected void updateItem(RegisterRow r, boolean empty) {
                super.updateItem(r, empty);
                pseudoClassStateChanged(CHANGED, !empty && r != null && r.changed());
            }
        });
        setOnMouseClicked(e -> {
            RegisterRow r = getSelectionModel().getSelectedItem();
            if (r != null && e.getClickCount() == 2) {
                controller.goToRuntime(r.value());
            }
        });
    }
}
