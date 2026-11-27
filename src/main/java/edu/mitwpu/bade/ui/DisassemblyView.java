package edu.mitwpu.bade.ui;

import edu.mitwpu.bade.app.AppController;
import edu.mitwpu.bade.app.AppState;
import edu.mitwpu.bade.app.DisassemblyBlock;
import edu.mitwpu.bade.app.Hex;
import edu.mitwpu.bade.arch.Instruction;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.css.PseudoClass;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;

import java.util.List;
import java.util.function.Function;

/**
 * Disassembly of the function containing the current address. Produced per function on demand
 * (the controller caches it). The gutter toggles breakpoints; the PC row is highlighted.
 */
final class DisassemblyView extends BorderPane {
    private static final PseudoClass PC = PseudoClass.getPseudoClass("pc");
    private static final PseudoClass BP = PseudoClass.getPseudoClass("bp");

    private final AppState state;
    private final AppController controller;
    private final TableView<Instruction> table = new TableView<>();
    private final Label title = new Label();
    private final Label placeholder = new Label("Open a file and pick a function");
    private DisassemblyBlock block;
    private long requested = -1;
    private boolean selecting;

    DisassemblyView(AppState state, AppController controller) {
        this.state = state;
        this.controller = controller;
        title.getStyleClass().add("view-title");
        title.setMaxWidth(Double.MAX_VALUE);
        placeholder.getStyleClass().add("message");
        table.setPlaceholder(placeholder);
        table.getStyleClass().add("mono");
        table.setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);
        setTop(title);
        setCenter(table);

        TableColumn<Instruction, String> gutter = new TableColumn<>("");
        gutter.setPrefWidth(28);
        gutter.setSortable(false);
        gutter.setCellValueFactory(d -> new SimpleStringProperty(""));
        gutter.setCellFactory(c -> new TableCell<>() {
            {
                getStyleClass().add("gutter");
                setOnMouseClicked(e -> {
                    Instruction i = getTableRow() == null ? null : getTableRow().getItem();
                    if (i != null && e.getButton() == MouseButton.PRIMARY) {
                        controller.toggleBreakpoint(i.address());
                        e.consume();
                    }
                });
            }

            @Override
            protected void updateItem(String s, boolean empty) {
                super.updateItem(s, empty);
                Instruction i = empty || getTableRow() == null ? null : getTableRow().getItem();
                setText(i != null && controller.hasBreakpointAt(i.address()) ? "●" : "");
            }
        });
        table.getColumns().add(gutter);
        col("Address", 110, i -> Hex.addr(i.address()));
        col("Bytes", 165, i -> Hex.bytes(i.bytes()));
        col("Mnemonic", 80, Instruction::mnemonic);
        col("Operands", 230, Instruction::operands);
        col("Symbol / target", 180, i -> i.branchTarget().isPresent()
                ? controller.targetName(i.branchTarget().getAsLong()) : "");

        table.setRowFactory(t -> new TableRow<>() {
            @Override
            protected void updateItem(Instruction i, boolean empty) {
                super.updateItem(i, empty);
                Long pc = state.pc.get();
                pseudoClassStateChanged(PC, !empty && i != null && pc != null && pc == i.address());
                pseudoClassStateChanged(BP, !empty && i != null && controller.hasBreakpointAt(i.address()));
            }
        });

        table.getSelectionModel().selectedItemProperty().addListener((o, a, i) -> {
            if (i != null && !selecting) {
                controller.goTo(i.address());
            }
        });
        table.setOnMouseClicked(e -> {
            Instruction i = table.getSelectionModel().getSelectedItem();
            if (i != null && e.getClickCount() == 2 && i.branchTarget().isPresent()) {
                controller.goTo(i.branchTarget().getAsLong());
            }
        });
        table.setOnKeyPressed(e -> {
            Instruction i = table.getSelectionModel().getSelectedItem();
            if (i == null) {
                return;
            }
            if (e.getCode() == KeyCode.F9) {
                controller.toggleBreakpoint(i.address());
                e.consume();
            } else if (e.getCode() == KeyCode.ENTER && i.branchTarget().isPresent()) {
                controller.goTo(i.branchTarget().getAsLong());
                e.consume();
            }
        });
        MenuItem bp = new MenuItem("Toggle breakpoint (F9)");
        bp.setOnAction(e -> selected().ifPresent(i -> controller.toggleBreakpoint(i.address())));
        MenuItem follow = new MenuItem("Go to branch target (Enter)");
        follow.setOnAction(e -> selected().filter(i -> i.branchTarget().isPresent())
                .ifPresent(i -> controller.goTo(i.branchTarget().getAsLong())));
        MenuItem mark = new MenuItem("Toggle bookmark");
        mark.setOnAction(e -> controller.toggleBookmark());
        table.setContextMenu(new ContextMenu(bp, follow, mark));

        state.currentAddress.addListener((o, a, addr) -> show(addr));
        state.pc.addListener((o, a, b) -> table.refresh());
        state.breakpoints.addListener((ListChangeListener<Object>) c -> table.refresh());
        state.binary.addListener((o, a, b) -> {
            block = null;
            requested = -1;
            table.setItems(FXCollections.observableArrayList());
            title.setText("");
            placeholder.setText(b == null ? "Open a file and pick a function" : "");
        });
        state.stopCount.addListener((o, a, b) -> {
            // memory-backed blocks may have changed; reload them at the new stop
            if (block != null && block.fromMemory()) {
                block = null;
                show(state.currentAddress.get());
            }
        });
    }

    private java.util.Optional<Instruction> selected() {
        return java.util.Optional.ofNullable(table.getSelectionModel().getSelectedItem());
    }

    private void col(String name, double width, Function<Instruction, String> f) {
        TableColumn<Instruction, String> c = new TableColumn<>(name);
        c.setCellValueFactory(d -> new SimpleStringProperty(f.apply(d.getValue())));
        c.setPrefWidth(width);
        c.setSortable(false);
        table.getColumns().add(c);
    }

    private void show(Long addr) {
        if (addr == null) {
            return;
        }
        if (block != null && block.contains(addr)) {
            select(addr);
            return;
        }
        requested = addr;
        controller.disassemble(addr, blk -> {
            Long now = state.currentAddress.get();
            if (requested != addr || now == null || now.longValue() != addr) {
                return;   // the user moved on
            }
            setBlock(blk);
            select(addr);
        });
    }

    private void setBlock(DisassemblyBlock blk) {
        block = blk;
        if (blk.error().isPresent()) {
            title.setText("");
            placeholder.setText(blk.error().get());
            table.setItems(FXCollections.observableArrayList());
            return;
        }
        String range = Hex.addr(blk.start()) + " - " + Hex.addr(blk.end());
        title.setText(blk.title() + "   [" + range + ", " + blk.instructions().size() + " instructions]"
                + (blk.truncated() ? "   (truncated)" : ""));
        placeholder.setText("No instructions");
        table.setItems(FXCollections.observableArrayList(blk.instructions()));
    }

    private void select(long addr) {
        List<Instruction> items = table.getItems();
        int idx = indexOf(items, addr);
        if (idx < 0) {
            return;
        }
        selecting = true;
        try {
            table.getSelectionModel().clearAndSelect(idx);
        } finally {
            selecting = false;
        }
        table.scrollTo(Math.max(0, idx - 5));
    }

    /** Index of the instruction at or just before {@code addr}. */
    static int indexOf(List<Instruction> items, long addr) {
        int lo = 0;
        int hi = items.size() - 1;
        int found = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (Long.compareUnsigned(items.get(mid).address(), addr) <= 0) {
                found = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return found;
    }
}
