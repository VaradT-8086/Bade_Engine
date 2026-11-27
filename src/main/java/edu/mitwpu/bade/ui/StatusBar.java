package edu.mitwpu.bade.ui;

import edu.mitwpu.bade.app.AppState;
import edu.mitwpu.bade.app.FxBackground;
import edu.mitwpu.bade.app.Hex;
import edu.mitwpu.bade.app.SessionState;
import edu.mitwpu.bade.arch.ResolvedAddress;
import javafx.beans.Observable;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;

/** Session state, address details for the current address, and messages. */
final class StatusBar extends HBox {
    private final AppState state;
    private final Label session = new Label();
    private final Label va = new Label();
    private final Label offset = new Label();
    private final Label runtime = new Label();
    private final Label function = new Label();
    private final Label source = new Label();
    private final Label message = new Label();
    private final Label notice = new Label();
    private final Label debuggerProblem = new Label();

    StatusBar(AppState state, FxBackground bg) {
        this.state = state;
        getStyleClass().add("status-bar");
        session.setStyle("-fx-font-weight: bold;");
        notice.getStyleClass().add("notice");
        ProgressIndicator busy = new ProgressIndicator();
        busy.setPrefSize(16, 16);
        busy.visibleProperty().bind(bg.activeProperty().greaterThan(0).or(state.loading));
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        message.setMinWidth(0);
        debuggerProblem.getStyleClass().add("notice");
        debuggerProblem.textProperty().bind(javafx.beans.binding.Bindings.createStringBinding(
                () -> state.gdbProblem.get() == null ? "" : "Debugging disabled: " + state.gdbProblem.get(), state.gdbProblem));
        getChildren().addAll(session, va, offset, runtime, function, source, spacer, message, notice, debuggerProblem, busy);
        message.textProperty().bind(state.status);
        notice.textProperty().bind(state.disassemblerNotice);
        for (Observable o : new Observable[] {state.session, state.currentAddress, state.currentResolved,
                state.loadBase, state.pcMapping, state.pc}) {
            o.addListener(x -> refresh());
        }
        refresh();
    }

    private void refresh() {
        SessionState s = state.session.get();
        session.setText(s.label());
        Long addr = state.currentAddress.get();
        if (addr == null) {
            for (Label l : new Label[] {va, offset, runtime, function, source}) {
                l.setText("");
            }
            return;
        }
        va.setText("VA " + Hex.addr(addr));
        ResolvedAddress r = state.currentResolved.get();
        boolean fresh = r != null && r.address() == addr;
        offset.setText(fresh && r.fileOffset() >= 0 ? "File offset " + Hex.addr(r.fileOffset()) : "");
        Long base = state.loadBase.get();
        boolean live = base != null && (s == SessionState.STOPPED || s == SessionState.RUNNING);
        String rt = live ? "Runtime " + Hex.addr(addr + base) : "";
        Long pc = state.pc.get();
        if (live && state.pcMapping.get() != null && pc != null && pc.longValue() == addr) {
            rt += " (" + state.pcMapping.get() + ")";
        }
        runtime.setText(rt);
        if (fresh && !r.function().equals("?")) {
            function.setText(r.function() + (r.offsetInFunction() != 0 ? "+" + Hex.addr(r.offsetInFunction()) : ""));
        } else {
            function.setText(fresh ? r.section().equals("?") ? "" : r.section() : "");
        }
        source.setText(fresh ? r.source().map(x -> fileName(x.file()) + ":" + x.line()).orElse("") : "");
    }

    private static String fileName(String p) {
        int i = p.lastIndexOf('/');
        return i >= 0 ? p.substring(i + 1) : p;
    }
}
