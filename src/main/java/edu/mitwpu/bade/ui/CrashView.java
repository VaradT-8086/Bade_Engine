package edu.mitwpu.bade.ui;

import edu.mitwpu.bade.app.AppController;
import edu.mitwpu.bade.app.AppState;
import edu.mitwpu.bade.app.CrashReport;
import edu.mitwpu.bade.app.FrameRow;
import edu.mitwpu.bade.app.Hex;
import javafx.collections.FXCollections;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.VBox;

/** Details of the last crash: signal, faulting instruction, source line and backtrace. */
final class CrashView extends BorderPane {
    private final Label empty = new Label("No crash. When the program stops on a signal (for example SIGSEGV), the details appear here.");

    CrashView(AppState state, AppController controller) {
        empty.getStyleClass().add("message");
        setCenter(empty);
        state.crash.addListener((o, a, c) -> show(c, controller));
    }

    private void show(CrashReport c, AppController controller) {
        if (c == null) {
            setCenter(empty);
            return;
        }
        Label title = new Label(c.signal() + ": " + c.explanation());
        title.getStyleClass().add("crash-title");
        title.setWrapText(true);
        Label where = new Label("In " + c.function() + " at "
                + (c.pcInsideBinary() ? Hex.addr(c.staticPc()) : "an address outside the binary"));
        Label instr = new Label("Faulting instruction: " + c.instruction().orElse("(not available)"));
        instr.getStyleClass().add("mono");
        Label src = new Label("Source: " + c.source().map(s -> s.file() + ":" + s.line()).orElse("(not available)"));
        Label btTitle = new Label("Backtrace" + (c.backtraceTruncated() ? " (first " + c.backtrace().size() + " frames)" : "") + ":");
        ListView<FrameRow> bt = new ListView<>(FXCollections.observableArrayList(c.backtrace()));
        bt.getStyleClass().add("mono");
        bt.setCellFactory(v -> new ListCell<>() {
            @Override
            protected void updateItem(FrameRow f, boolean e) {
                super.updateItem(f, e);
                setText(e || f == null ? null : f.describe());
            }
        });
        bt.setOnMouseClicked(e -> {
            FrameRow f = bt.getSelectionModel().getSelectedItem();
            if (f != null && f.insideBinary()) {
                controller.goTo(f.staticAddress());
            }
        });
        VBox box = new VBox(6, title, where, instr, src, btTitle);
        box.setStyle("-fx-padding: 8;");
        BorderPane p = new BorderPane();
        p.setTop(box);
        p.setCenter(bt);
        setCenter(p);
    }
}
