package edu.mitwpu.bade.ui;

import edu.mitwpu.bade.app.AppController;
import edu.mitwpu.bade.app.AppState;
import edu.mitwpu.bade.app.HexBlock;
import edu.mitwpu.bade.app.SessionState;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.layout.BorderPane;

/** Bytes at the current address: process memory while paused, otherwise the file's bytes. */
final class HexView extends BorderPane {
    private final AppState state;
    private final AppController controller;
    private final Label title = new Label();
    private final TextArea text = new TextArea();
    private long requestSeq;

    HexView(AppState state, AppController controller) {
        this.state = state;
        this.controller = controller;
        title.getStyleClass().add("view-title");
        text.setEditable(false);
        text.getStyleClass().add("mono");
        setTop(title);
        setCenter(text);
        state.currentAddress.addListener((o, a, b) -> refresh());
        state.stopCount.addListener((o, a, b) -> refresh());
        state.session.addListener((o, a, b) -> {
            if (a == SessionState.STOPPED || b == SessionState.STOPPED) {
                refresh();
            }
        });
    }

    private void refresh() {
        Long addr = state.currentAddress.get();
        if (addr == null) {
            title.setText("");
            text.clear();
            return;
        }
        long seq = ++requestSeq;
        controller.readHex(addr, h -> {
            if (seq == requestSeq) {
                show(h);
            }
        });
    }

    private void show(HexBlock h) {
        if (h.message().isPresent()) {
            title.setText(h.message().get());
            text.clear();
            return;
        }
        title.setText((h.fromMemory() ? "Process memory at " : "File bytes at ") + String.format("0x%x", h.address())
                + " (" + h.bytes().length + " bytes)");
        text.setText(format(h.address(), h.bytes()));
    }

    static String format(long base, byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (int row = 0; row < b.length; row += 16) {
            sb.append(String.format("%016x  ", base + row));
            StringBuilder ascii = new StringBuilder();
            for (int i = 0; i < 16; i++) {
                if (row + i < b.length) {
                    int v = b[row + i] & 0xFF;
                    sb.append(String.format("%02x ", v));
                    ascii.append(v >= 0x20 && v < 0x7F ? (char) v : '.');
                } else {
                    sb.append("   ");
                }
                if (i == 7) {
                    sb.append(' ');
                }
            }
            sb.append(" |").append(ascii).append("|\n");
        }
        return sb.toString();
    }
}
