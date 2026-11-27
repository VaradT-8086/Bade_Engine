package edu.mitwpu.bade.ui;

import edu.mitwpu.bade.app.AppState;
import edu.mitwpu.bade.app.Hex;
import edu.mitwpu.bade.arch.ArchRegistry;
import edu.mitwpu.bade.binary.ElfBinary;
import edu.mitwpu.bade.binary.ElfHeader;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.GridPane;

/** The ELF header and a summary of the open file. */
final class HeaderView extends ScrollPane {
    private final AppState state;
    private final GridPane grid = new GridPane();

    HeaderView(AppState state) {
        this.state = state;
        grid.setHgap(12);
        grid.setVgap(4);
        grid.setStyle("-fx-padding: 10;");
        setContent(grid);
        setFitToWidth(true);
        state.binary.addListener((o, a, b) -> refresh());
        state.disassemblerNotice.addListener((o, a, b) -> refresh());
        state.disassemblyProblem.addListener((o, a, b) -> refresh());
        refresh();
    }

    private void refresh() {
        grid.getChildren().clear();
        ElfBinary b = state.binary.get();
        if (b == null) {
            Label l = new Label("No file open.");
            l.getStyleClass().add("message");
            grid.add(l, 0, 0);
            return;
        }
        ElfHeader h = b.header();
        int r = 0;
        row(r++, "File", b.path().toString());
        row(r++, "Type", typeName(h));
        row(r++, "Machine", ArchRegistry.machineName(h.machine()) + " (" + h.machine() + ")");
        row(r++, "Entry point", Hex.addr(h.entry()));
        row(r++, "PIE", h.isPie() ? "yes (addresses are relative to the load base)" : "no");
        row(r++, "Class", h.elfClass() == 2 ? "ELF64" : "ELF" + h.elfClass());
        row(r++, "Endianness", h.endianness() == 1 ? "little-endian" : "big-endian");
        row(r++, "Sections", Integer.toString(b.sections().size()));
        row(r++, "Functions", Integer.toString(b.functions().size()));
        row(r++, "Debug info", state.hasDebugInfo.get() ? "yes" : "no (build with -g for source lines)");
        String dis = state.disassemblyProblem.get() != null ? state.disassemblyProblem.get()
                : state.disassemblerNotice.get() != null ? state.disassemblerNotice.get()
                : state.backend.get() != null ? state.backend.get().name() : "?";
        row(r++, "Disassembly", dis);
        if (state.notRunnableReason.get() != null) {
            row(r++, "Run", state.notRunnableReason.get());
        }
        if (!b.warnings().isEmpty()) {
            row(r, "Warnings", b.warnings().size() + " (see the Warnings tab)");
        }
    }

    static String typeName(ElfHeader h) {
        return switch (h.type()) {
            case ElfHeader.ET_REL -> "REL (relocatable object)";
            case ElfHeader.ET_EXEC -> "EXEC (executable)";
            case ElfHeader.ET_DYN -> h.isPie() ? "DYN (position-independent executable)" : "DYN (shared library)";
            case ElfHeader.ET_CORE -> "CORE";
            default -> "unknown (" + h.type() + ")";
        };
    }

    private void row(int r, String key, String value) {
        Label k = new Label(key);
        k.setStyle("-fx-font-weight: bold;");
        k.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);   // keys never shrink to "..."
        k.setAlignment(javafx.geometry.Pos.TOP_LEFT);
        javafx.scene.layout.GridPane.setValignment(k, javafx.geometry.VPos.TOP);
        Label v = new Label(value);
        v.setWrapText(true);
        grid.add(k, 0, r);
        grid.add(v, 1, r);
    }
}
