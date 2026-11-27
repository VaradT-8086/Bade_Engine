package edu.mitwpu.bade.ui;

import edu.mitwpu.bade.app.AppController;
import edu.mitwpu.bade.app.AppState;
import edu.mitwpu.bade.app.Hex;
import edu.mitwpu.bade.binary.ElfBinary;
import edu.mitwpu.bade.binary.Section;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;

import java.util.function.Function;

/** Section headers. Clicking a section with an address goes to it. */
final class SectionsView extends TableView<Section> {
    SectionsView(AppState state, AppController controller) {
        getStyleClass().add("mono");
        col("#", 40, s -> s.isPseudo() ? "-" : Integer.toString(s.index()));
        col("Name", 140, s -> s.name() + (s.bad() ? " (bad)" : ""));
        col("Type", 90, s -> typeName(s.type()));
        col("Address", 110, s -> Hex.addr(s.addr()));
        col("Offset", 90, s -> Hex.addr(s.offset()));
        col("Size", 90, s -> Hex.addr(s.size()));
        col("Flags", 60, SectionsView::flags);
        setPlaceholder(new Label("No file open"));
        setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);
        state.binary.addListener((o, a, b) -> setItems(b == null ? FXCollections.observableArrayList()
                : FXCollections.observableArrayList(b.sections())));
        setOnMouseClicked(e -> {
            Section s = getSelectionModel().getSelectedItem();
            ElfBinary b = state.binary.get();
            if (s != null && b != null && s.isAlloc() && s.size() > 0) {
                controller.goTo(s.addr());
            }
        });
    }

    private void col(String title, double width, Function<Section, String> f) {
        TableColumn<Section, String> c = new TableColumn<>(title);
        c.setCellValueFactory(d -> new SimpleStringProperty(f.apply(d.getValue())));
        c.setPrefWidth(width);
        c.setSortable(false);
        getColumns().add(c);
    }

    static String typeName(int t) {
        return switch (t) {
            case 0 -> "NULL";
            case 1 -> "PROGBITS";
            case 2 -> "SYMTAB";
            case 3 -> "STRTAB";
            case 4 -> "RELA";
            case 5 -> "HASH";
            case 6 -> "DYNAMIC";
            case 7 -> "NOTE";
            case 8 -> "NOBITS";
            case 9 -> "REL";
            case 11 -> "DYNSYM";
            case 14 -> "INIT_ARRAY";
            case 15 -> "FINI_ARRAY";
            case 0x6ffffff6 -> "GNU_HASH";
            case 0x6ffffffe -> "VERNEED";
            case 0x6fffffff -> "VERSYM";
            default -> String.format("0x%x", t);
        };
    }

    static String flags(Section s) {
        StringBuilder sb = new StringBuilder();
        if ((s.flags() & Section.SHF_WRITE) != 0) {
            sb.append('W');
        }
        if (s.isAlloc()) {
            sb.append('A');
        }
        if (s.isExecutable()) {
            sb.append('X');
        }
        if ((s.flags() & Section.SHF_COMPRESSED) != 0) {
            sb.append('C');
        }
        return sb.toString();
    }
}
