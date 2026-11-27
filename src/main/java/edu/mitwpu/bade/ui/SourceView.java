package edu.mitwpu.bade.ui;

import edu.mitwpu.bade.app.AppController;
import edu.mitwpu.bade.app.AppState;
import edu.mitwpu.bade.app.SourceText;
import edu.mitwpu.bade.arch.ResolvedAddress;
import edu.mitwpu.bade.arch.SourceLocation;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.css.PseudoClass;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.stage.DirectoryChooser;

import java.io.File;
import java.util.Optional;

/** The source line for the current address, with "Locate file..." when the file is not found. */
final class SourceView extends BorderPane {
    private static final PseudoClass CURRENT = PseudoClass.getPseudoClass("current-line");

    private final AppState state;
    private final AppController controller;
    private final Label title = new Label();
    private final Button locate = new Button("Locate file...");
    private final ListView<String> lines = new ListView<>();
    private final Label message = new Label();
    private String shownRequest;
    private boolean shownFound;
    private int currentLine = -1;
    private long seq;

    SourceView(AppState state, AppController controller) {
        this.state = state;
        this.controller = controller;
        title.getStyleClass().add("view-title");
        message.getStyleClass().add("message");
        lines.getStyleClass().add("mono");
        lines.setCellFactory(v -> new ListCell<>() {
            @Override
            protected void updateItem(String s, boolean empty) {
                super.updateItem(s, empty);
                if (empty || s == null) {
                    setText(null);
                    pseudoClassStateChanged(CURRENT, false);
                } else {
                    setText(String.format("%5d  %s", getIndex() + 1, s));
                    pseudoClassStateChanged(CURRENT, getIndex() + 1 == currentLine);
                }
            }
        });
        locate.setVisible(false);
        locate.setManaged(false);
        locate.setOnAction(e -> chooseDirectory());
        HBox top = new HBox(8, title, locate);
        top.setStyle("-fx-alignment: center-left; -fx-padding: 0 6 0 0;");
        setTop(top);
        setCenter(message);

        state.currentResolved.addListener((o, a, b) -> refresh());
        state.binary.addListener((o, a, b) -> {
            shownRequest = null;
            refresh();
        });
        state.sourceDirs.addListener((ListChangeListener<Object>) c -> {
            shownRequest = null;
            refresh();
        });
        refresh();
    }

    private void refresh() {
        if (state.binary.get() == null) {
            showMessage("", "No file open");
            return;
        }
        if (!state.hasDebugInfo.get()) {
            showMessage("", "No debug information (build with -g)");
            return;
        }
        ResolvedAddress r = state.currentResolved.get();
        Optional<SourceLocation> loc = r == null ? Optional.empty() : r.source();
        if (loc.isEmpty()) {
            showMessage("", "No source line for this address");
            return;
        }
        SourceLocation l = loc.get();
        if (l.file().equals(shownRequest) && shownFound) {
            highlight(l.line());
            title.setText(l.file() + ":" + l.line());
            return;
        }
        long my = ++seq;
        controller.loadSource(l, st -> {
            if (my == seq) {
                show(st, l);
            }
        });
    }

    private void show(SourceText st, SourceLocation l) {
        shownRequest = l.file();
        shownFound = st.found().isPresent() && st.error().isEmpty();
        if (!shownFound) {
            showMessage("", st.error().orElse("Source not available: " + l.file()));
            locate.setVisible(st.found().isEmpty());
            locate.setManaged(st.found().isEmpty());
            return;
        }
        locate.setVisible(false);
        locate.setManaged(false);
        title.setText(st.found().get() + ":" + l.line());
        lines.setItems(FXCollections.observableArrayList(st.lines()));
        setCenter(lines);
        highlight(l.line());
    }

    private void highlight(int line) {
        currentLine = line;
        lines.refresh();
        if (line >= 1 && line <= lines.getItems().size()) {
            lines.getSelectionModel().clearAndSelect(line - 1);
            lines.scrollTo(Math.max(0, line - 6));
        }
    }

    private void showMessage(String t, String m) {
        title.setText(t);
        message.setText(m);
        setCenter(message);
        locate.setVisible(false);
        locate.setManaged(false);
        shownFound = false;
    }

    private void chooseDirectory() {
        DirectoryChooser dc = new DirectoryChooser();
        dc.setTitle("Folder containing " + shownRequest);
        if (!state.sourceDirs.isEmpty()) {
            File f = state.sourceDirs.get(0).toFile();
            if (f.isDirectory()) {
                dc.setInitialDirectory(f);
            }
        }
        File dir = dc.showDialog(getScene() == null ? null : getScene().getWindow());
        if (dir != null) {
            controller.addSourceDirectory(dir.toPath());
        }
    }
}
