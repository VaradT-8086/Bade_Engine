package edu.mitwpu.bade.ui;

import edu.mitwpu.bade.app.AppController;
import edu.mitwpu.bade.app.AppState;
import edu.mitwpu.bade.app.FxBackground;
import edu.mitwpu.bade.app.LogSetup;
import edu.mitwpu.bade.app.Modules;
import edu.mitwpu.bade.app.SessionState;
import edu.mitwpu.bade.arch.Instruction;
import edu.mitwpu.bade.binary.Symbol;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Labeled;
import javafx.scene.control.ListView;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputControl;
import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import javafx.stage.Window;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Drives the real BADE window in-process, the way a user would: it presses the real toolbar
 * buttons, clicks list items and the breakpoint gutter, answers dialogs, and saves screenshots
 * to {@code target/demo-shots/}. Only the native file chooser is bypassed
 * ({@link MainWindow#openChosen} is what runs after a file is picked).
 */
final class UiDriver {
    static final Path SHOTS = Path.of("target", "demo-shots");
    private static final PseudoClass PC = PseudoClass.getPseudoClass("pc");

    final Stage stage;
    final AppState state;
    final AppController controller;
    final MainWindow window;
    final List<Throwable> uncaught = new CopyOnWriteArrayList<>();
    private int shot;

    private UiDriver(Stage stage, AppState state, AppController controller, MainWindow window) {
        this.stage = stage;
        this.state = state;
        this.controller = controller;
        this.window = window;
    }

    /** Starts the toolkit and opens the main window with the real modules, wired as in BadeApp. */
    static UiDriver start() throws Exception {
        CompletableFuture<Void> up = new CompletableFuture<>();
        Platform.startup(() -> up.complete(null));
        up.get(20, TimeUnit.SECONDS);
        Platform.setImplicitExit(false);
        Files.createDirectories(SHOTS);
        UiDriver d = onFx(() -> {
            LogSetup.init();
            Stage stage = new Stage();
            AppState state = new AppState();
            FxBackground bg = new FxBackground();
            AppController c = new AppController(state, Modules.real(), Platform::runLater, bg, Dialogs::showError);
            MainWindow w = new MainWindow(stage, state, c, bg);
            w.show();
            c.checkDebugger();
            return new UiDriver(stage, state, c, w);
        });
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> d.uncaught.add(e));
        return d;
    }

    void stop() throws Exception {
        onFx(() -> {
            stage.close();
            controller.shutdown();
            return null;
        });
        Platform.exit();
    }

    // ------------------------------------------------------------------ FX thread helpers

    static <T> T onFx(Callable<T> c) throws Exception {
        CompletableFuture<T> f = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                f.complete(c.call());
            } catch (Throwable t) {
                f.completeExceptionally(t);
            }
        });
        return f.get(15, TimeUnit.SECONDS);
    }

    void fx(Runnable r) throws Exception {
        onFx(() -> {
            r.run();
            return null;
        });
    }

    /** For actions that may open a modal dialog: does not wait for the action to return. */
    void fxLater(Runnable r) {
        Platform.runLater(r);
    }

    <T> T get(Supplier<T> s) throws Exception {
        return onFx(s::get);
    }

    /** Polls a condition on the FX thread. Fails at once if an unexpected dialog shows up. */
    void await(String what, Supplier<Boolean> cond, long seconds) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < end) {
            if (onFx(cond::get)) {
                return;
            }
            Optional<String> dlg = onFx(() -> dialog().map(UiDriver::allText));
            if (dlg.isPresent()) {
                screenshotDialog("unexpected-dialog");
                fail("Unexpected dialog while waiting for " + what + ": " + dlg.get());
            }
            if (!uncaught.isEmpty()) {
                fail("Uncaught exception while waiting for " + what, uncaught.get(0));
            }
            Thread.sleep(40);
        }
        screenshot("timeout");
        fail("Timed out waiting for " + what + "; session=" + get(() -> state.session.get())
                + " status=" + get(() -> state.status.get()));
    }

    void await(String what, Supplier<Boolean> cond) throws Exception {
        await(what, cond, 20);
    }

    void awaitSession(SessionState s) throws Exception {
        await("session " + s, () -> state.session.get() == s);
    }

    // ------------------------------------------------------------------ finding nodes

    Parent root() {
        return stage.getScene().getRoot();
    }

    static List<Node> all(Parent p) {
        List<Node> out = new ArrayList<>();
        collect(p, out);
        return out;
    }

    private static void collect(Node n, List<Node> out) {
        out.add(n);
        if (n instanceof Parent p) {
            for (Node c : p.getChildrenUnmodifiable()) {
                collect(c, out);
            }
        }
    }

    /** Every visible text under a node: labels, buttons, text nodes and text fields. */
    static String allText(Node n) {
        StringBuilder sb = new StringBuilder();
        List<Node> nodes = n instanceof Parent p ? all(p) : List.of(n);
        for (Node x : nodes) {
            String t = x instanceof Labeled l ? l.getText()
                    : x instanceof Text tx && !(tx.getParent() instanceof Labeled) ? tx.getText()
                    : x instanceof TextInputControl ti ? ti.getText() : null;
            if (t != null && !t.isEmpty()) {
                sb.append(t).append('\n');
            }
        }
        return sb.toString();
    }

    Button button(String text) {
        for (Node n : root().lookupAll(".button")) {
            if (n instanceof Button b && text.equals(b.getText())) {
                return b;
            }
        }
        throw new AssertionError("No button " + text);
    }

    /** Presses a toolbar button; fails if it is disabled (the user could not click it). */
    void press(String text) throws Exception {
        String err = onFx(() -> {
            Button b = button(text);
            if (b.isDisabled()) {
                return "Button " + text + " is disabled (session " + state.session.get() + ")";
            }
            b.fire();
            return null;
        });
        if (err != null) {
            fail(err);
        }
    }

    boolean enabled(String text) throws Exception {
        return get(() -> !button(text).isDisabled());
    }

    TabPane tabPaneWith(String tabText) {
        for (Node n : root().lookupAll(".tab-pane")) {
            if (n instanceof TabPane tp && tp.getTabs().stream().anyMatch(t -> t.getText().startsWith(tabText))) {
                return tp;
            }
        }
        throw new AssertionError("No tab " + tabText);
    }

    Tab tab(String text) {
        return tabPaneWith(text).getTabs().stream().filter(t -> t.getText().startsWith(text)).findFirst().orElseThrow();
    }

    void selectTab(String text) throws Exception {
        fx(() -> tabPaneWith(text).getSelectionModel().select(tab(text)));
    }

    String selectedTab(String anyTabInPane) throws Exception {
        return get(() -> tabPaneWith(anyTabInPane).getSelectionModel().getSelectedItem().getText());
    }

    String tabText(String text) throws Exception {
        return get(() -> allText(tab(text).getContent()));
    }

    @SuppressWarnings("unchecked")
    ListView<Symbol> functionsList() {
        Node content = tab("Functions").getContent();
        for (Node n : all((Parent) content)) {
            if (n instanceof ListView<?> lv) {
                return (ListView<Symbol>) lv;
            }
        }
        throw new AssertionError("No functions list");
    }

    /** Types into the Functions filter box and clicks the function with this exact name. */
    void clickFunction(String name) throws Exception {
        selectTab("Functions");
        fx(() -> {
            for (Node n : all((Parent) tab("Functions").getContent())) {
                if (n instanceof TextField tf) {
                    tf.setText(name);
                }
            }
        });
        String err = onFx(() -> {
            ListView<Symbol> lv = functionsList();
            Optional<Symbol> s = lv.getItems().stream().filter(x -> x.name().equals(name)).findFirst();
            if (s.isEmpty()) {
                return "Function " + name + " is not in the list";
            }
            lv.getSelectionModel().select(s.get());
            lv.fireEvent(click());
            return null;
        });
        if (err != null) {
            fail(err);
        }
        fx(() -> {
            for (Node n : all((Parent) tab("Functions").getContent())) {
                if (n instanceof TextField tf) {
                    tf.setText("");
                }
            }
        });
    }

    static MouseEvent click() {
        return new MouseEvent(MouseEvent.MOUSE_CLICKED, 1, 1, 1, 1, MouseButton.PRIMARY, 1,
                false, false, false, false, true, false, false, true, false, true, null);
    }

    @SuppressWarnings("unchecked")
    TableView<Instruction> disassembly() {
        for (Node n : root().lookupAll(".table-view")) {
            if (n instanceof TableView<?> tv && tv.getColumns().stream().anyMatch(c -> "Mnemonic".equals(c.getText()))) {
                return (TableView<Instruction>) tv;
            }
        }
        throw new AssertionError("No disassembly table");
    }

    String disassemblyTitle() throws Exception {
        return get(this::titleNow);
    }

    /** The disassembly title; call on the FX thread (inside await conditions). */
    String titleNow() {
        Node n = disassembly().getParent();
        return n instanceof javafx.scene.layout.BorderPane bp && bp.getTop() instanceof Labeled l ? l.getText() : "";
    }

    /** Text of one disassembly column for every row. */
    List<String> disassemblyColumn(String name) throws Exception {
        return get(() -> {
            TableView<Instruction> t = disassembly();
            @SuppressWarnings("unchecked")
            TableColumn<Instruction, String> col = (TableColumn<Instruction, String>) t.getColumns().stream()
                    .filter(c -> name.equals(c.getText())).findFirst().orElseThrow();
            List<String> out = new ArrayList<>();
            for (int i = 0; i < t.getItems().size(); i++) {
                out.add(col.getCellData(i));
            }
            return out;
        });
    }

    /** Clicks the breakpoint gutter of the row showing this address (it must be on screen). */
    void clickGutter(long address) throws Exception {
        fx(() -> {   // scroll it into view first, as a user would
            TableView<Instruction> t = disassembly();
            for (int i = 0; i < t.getItems().size(); i++) {
                if (t.getItems().get(i).address() == address && gutterCell(address).isEmpty()) {
                    t.scrollTo(Math.max(0, i - 2));
                }
            }
        });
        await("gutter row for 0x" + Long.toHexString(address), () -> gutterCell(address).isPresent());
        fx(() -> gutterCell(address).orElseThrow().fireEvent(click()));
    }

    private Optional<TableCell<?, ?>> gutterCell(long address) {
        for (Node n : disassembly().lookupAll(".gutter")) {
            if (n instanceof TableCell<?, ?> c && c.getTableRow() != null
                    && c.getTableRow().getItem() instanceof Instruction i && i.address() == address
                    && c.isVisible()) {
                return Optional.of(c);
            }
        }
        return Optional.empty();
    }

    /** The address of the disassembly row highlighted as the PC, if one is on screen. */
    Optional<Long> highlightedPcRow() throws Exception {
        return get(this::highlightedPcRowNow);
    }

    /** Same, on the FX thread (inside await conditions). */
    Optional<Long> highlightedPcRowNow() {
        for (Node n : disassembly().lookupAll(".table-row-cell")) {
            if (n instanceof TableRow<?> r && r.isVisible() && r.getPseudoClassStates().contains(PC)
                    && r.getItem() instanceof Instruction i) {
                return Optional.of(i.address());
            }
        }
        return Optional.empty();
    }

    String statusBar() throws Exception {
        return get(() -> {
            for (Node n : all(root())) {
                if (n.getClass().getSimpleName().equals("StatusBar")) {
                    return allText(n).replace('\n', ' ');
                }
            }
            return "";
        });
    }

    // ------------------------------------------------------------------ dialogs

    static Optional<DialogPane> dialog() {
        for (Window w : Window.getWindows()) {
            if (w.isShowing() && w.getScene() != null && w.getScene().getRoot() instanceof DialogPane dp) {
                return Optional.of(dp);
            }
        }
        return Optional.empty();
    }

    Optional<String> dialogText() throws Exception {
        return get(() -> dialog().map(UiDriver::allText));
    }

    /** Waits for a dialog, screenshots it, and presses one of its buttons. Returns its text. */
    String answerDialog(String shotName, ButtonType answer) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < end && get(() -> dialog().isEmpty())) {
            Thread.sleep(40);
        }
        String text = dialogText().orElseThrow(() -> new AssertionError("No dialog appeared"));
        long sized = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < sized && get(() -> dialog().map(d -> d.getScene().getWindow().getWidth() < 260).orElse(false))) {
            Thread.sleep(40);
        }
        Thread.sleep(300);   // let it paint
        screenshotDialog(shotName);
        fx(() -> ((Button) dialog().orElseThrow().lookupButton(answer)).fire());
        await("dialog closed", () -> dialog().isEmpty());
        return text;
    }

    /** File > Open with this file; answers Yes if asked to stop the debug session. Waits for the load. */
    void open(Path file) throws Exception {
        boolean debugging = get(() -> state.session.get().isDebugging());
        fxLater(() -> window.openChosen(file));
        if (debugging) {
            String q = answerDialog("confirm-stop-session", ButtonType.YES);
            if (!q.contains("Stop the current debug session?")) {
                fail("Unexpected dialog: " + q);
            }
        }
        await("load " + file.getFileName(), () -> !state.loading.get() && state.binary.get() != null
                && state.binary.get().path().equals(file));
        await("disassembly shown", () -> state.currentAddress.get() != null);
    }

    // ------------------------------------------------------------------ screenshots

    void screenshot(String name) throws Exception {
        Thread.sleep(250);   // let layout and table cells settle
        Image img = onFx(() -> stage.getScene().snapshot(null));
        save(img, name);
    }

    void screenshotDialog(String name) throws Exception {
        Image img = onFx(() -> dialog().map(DialogPane::getScene).map(s -> s.snapshot(null)).orElse(null));
        if (img != null) {
            save(img, name);
        }
    }

    private void save(Image img, String name) throws IOException {
        int w = (int) img.getWidth();
        int h = (int) img.getHeight();
        int[] px = new int[w * h];
        img.getPixelReader().getPixels(0, 0, w, h, PixelFormat.getIntArgbInstance(), px, 0, w);
        BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        bi.setRGB(0, 0, w, h, px, 0, w);
        ImageIO.write(bi, "png", SHOTS.resolve(String.format("%02d-%s.png", ++shot, name)).toFile());
    }

    static Scene sceneOf(Node n) {
        return n.getScene();
    }
}
