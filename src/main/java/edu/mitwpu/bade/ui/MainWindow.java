package edu.mitwpu.bade.ui;

import edu.mitwpu.bade.app.AppController;
import edu.mitwpu.bade.app.AppState;
import edu.mitwpu.bade.app.Breakpoint;
import edu.mitwpu.bade.app.FxBackground;
import edu.mitwpu.bade.app.Hex;
import edu.mitwpu.bade.app.SessionState;
import edu.mitwpu.bade.app.SessionStore;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.BooleanBinding;
import javafx.collections.ListChangeListener;
import javafx.event.ActionEvent;
import javafx.event.EventHandler;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToolBar;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** The main window: toolbar, structure tabs, disassembly, registers and stack, bottom tabs, status bar. */
public final class MainWindow {
    private final Stage stage;
    private final AppState state;
    private final AppController controller;
    private final FxBackground bg;
    private final SessionStore sessions = SessionStore.defaultStore();
    /** Function-key shortcuts, handled by a scene filter so no control (or the menu bar's F10) eats them. */
    private final Map<KeyCombination, Runnable> keys = new LinkedHashMap<>();
    private File lastDir;

    public MainWindow(Stage stage, AppState state, AppController controller, FxBackground bg) {
        this.stage = stage;
        this.state = state;
        this.controller = controller;
        this.bg = bg;
    }

    public void show() {
        BorderPane root = new BorderPane();
        root.setTop(new VBox(menuBar(), toolBar()));
        root.setCenter(center());
        root.setBottom(new StatusBar(state, bg));

        Scene scene = new Scene(root, 1400, 860);
        scene.getStylesheets().add(MainWindow.class.getResource("bade.css").toExternalForm());
        scene.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            for (Map.Entry<KeyCombination, Runnable> k : keys.entrySet()) {
                if (k.getKey().match(e)) {
                    e.consume();
                    k.getValue().run();
                    return;
                }
            }
        });
        stage.setScene(scene);
        stage.titleProperty().bind(Bindings.createStringBinding(() -> state.binary.get() == null ? "BADE"
                : "BADE - " + state.binary.get().path().getFileName(), state.binary));
        Dialogs.setOwner(stage);
        stage.setMinWidth(1000);   // below this the toolbar overflows and the panes are unusable
        stage.setMinHeight(600);
        stage.show();
    }

    // ------------------------------------------------------------------ layout

    private Node center() {
        TabPane left = new TabPane();
        left.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        Tab warnings = new Tab("Warnings", new WarningsView(state));
        warnings.textProperty().bind(Bindings.createStringBinding(() -> "Warnings ("
                + (state.binary.get() == null ? 0 : state.binary.get().warnings().size()) + ")", state.binary));
        left.getTabs().addAll(new Tab("Header", new HeaderView(state)),
                new Tab("Sections", new SectionsView(state, controller)),
                new Tab("Functions", new FunctionsView(state, controller)),
                warnings);
        left.getSelectionModel().select(2);

        SplitPane right = new SplitPane(titled("Registers", new RegistersView(state, controller)),
                titled("Call Stack", new CallStackView(state, controller)));
        right.setOrientation(Orientation.VERTICAL);
        right.setDividerPositions(0.55);

        SplitPane top = new SplitPane(left, new DisassemblyView(state, controller), right);
        top.setDividerPositions(0.19, 0.74);

        TabPane bottom = new TabPane();
        bottom.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        Tab crash = new Tab("Crash", new CrashView(state, controller));
        Tab output = new Tab("Output", new OutputView(state));
        Tab source = new Tab("Source", new SourceView(state, controller));
        bottom.getTabs().addAll(source,
                new Tab("Hex", new HexView(state, controller)), output,
                new Tab("Input", new ProgramInputView(state)), crash);
        state.crash.addListener((o, a, c) -> {
            if (c != null) {
                bottom.getSelectionModel().select(crash);
            }
        });
        state.binary.addListener((o, a, b) -> {
            if (bottom.getSelectionModel().getSelectedItem() == crash) {
                bottom.getSelectionModel().select(source);   // the old crash is gone with the old file
            }
        });
        state.session.addListener((o, a, s) -> {
            if (s == SessionState.EXITED && state.crash.get() == null) {
                bottom.getSelectionModel().select(output);
            }
        });

        SplitPane all = new SplitPane(top, bottom);
        all.setOrientation(Orientation.VERTICAL);
        all.setDividerPositions(0.66);
        return all;
    }

    private static Node titled(String title, Node content) {
        Label l = new Label(title);
        l.getStyleClass().add("view-title");
        BorderPane p = new BorderPane(content);
        p.setTop(l);
        return p;
    }

    // ------------------------------------------------------------------ menus and toolbar

    private MenuBar menuBar() {
        Menu file = new Menu("File");
        file.getItems().addAll(
                item("Open...", new KeyCodeCombination(KeyCode.O, KeyCombination.SHORTCUT_DOWN), state.canOpen().not(), e -> openFile()),
                new SeparatorMenuItem(),
                item("Save Session", new KeyCodeCombination(KeyCode.S, KeyCombination.SHORTCUT_DOWN), state.binary.isNull(),
                        e -> controller.saveSession(sessions)),
                item("Load Session...", null, state.canOpen().not(), e -> loadSession()),
                new SeparatorMenuItem(),
                item("Exit", new KeyCodeCombination(KeyCode.Q, KeyCombination.SHORTCUT_DOWN), null, e -> stage.close()));

        Menu debug = new Menu("Debug");
        MenuItem run = fkey("Run", new KeyCodeCombination(KeyCode.F5), state.canRun().not(), controller::runOrRestart);
        run.textProperty().bind(runLabel());
        debug.getItems().addAll(run,
                fkey("Continue", new KeyCodeCombination(KeyCode.F8), state.canStep().not(), controller::cont),
                fkey("Pause", new KeyCodeCombination(KeyCode.F6), state.canPause().not(), controller::pause),
                fkey("Step Over", new KeyCodeCombination(KeyCode.F10), state.canStep().not(), controller::stepOver),
                fkey("Step Into", new KeyCodeCombination(KeyCode.F11), state.canStep().not(), controller::stepInto),
                fkey("Step Instruction", new KeyCodeCombination(KeyCode.F11, KeyCombination.SHIFT_DOWN), state.canStep().not(),
                        controller::stepInstruction),
                fkey("Step Out", new KeyCodeCombination(KeyCode.F8, KeyCombination.SHIFT_DOWN), state.canStep().not(),
                        controller::stepOut),
                fkey("Stop", new KeyCodeCombination(KeyCode.F5, KeyCombination.SHIFT_DOWN), state.canStop().not(), controller::stop),
                new SeparatorMenuItem(),
                item("Add Breakpoint...", new KeyCodeCombination(KeyCode.B, KeyCombination.SHORTCUT_DOWN), state.binary.isNull(),
                        e -> addBreakpoint()),
                breakpointsMenu(),
                new SeparatorMenuItem(),
                item("Restart Debugger", null, state.session.isNotEqualTo(SessionState.DEAD).and(state.session.isNotEqualTo(SessionState.EXITED)),
                        e -> controller.restartDebugger()));

        Menu go = new Menu("Go");
        go.getItems().addAll(
                item("Go to Address...", new KeyCodeCombination(KeyCode.G, KeyCombination.SHORTCUT_DOWN), state.binary.isNull(),
                        e -> goToAddress()),
                item("Go to PC", new KeyCodeCombination(KeyCode.P, KeyCombination.SHORTCUT_DOWN), state.pc.isNull(),
                        e -> controller.goTo(state.pc.get())),
                new SeparatorMenuItem(),
                item("Toggle Bookmark", new KeyCodeCombination(KeyCode.D, KeyCombination.SHORTCUT_DOWN), state.currentAddress.isNull(),
                        e -> controller.toggleBookmark()),
                bookmarksMenu());

        Menu help = new Menu("Help");
        help.getItems().add(item("Keyboard Shortcuts", null, null, e -> Dialogs.info("Keyboard shortcuts",
                "Ctrl+O  Open\nF5  Run / Restart\nF8  Continue\nF6  Pause\nF10  Step Over\nF11  Step Into\n"
                        + "Shift+F11  Step Instruction\nShift+F8  Step Out\nShift+F5  Stop\nF9  Toggle breakpoint on the selected instruction\n"
                        + "Ctrl+B  Add breakpoint\nCtrl+G  Go to address\nCtrl+P  Go to PC\nCtrl+D  Toggle bookmark\nCtrl+S  Save session")));
        return new MenuBar(file, debug, go, help);
    }

    private javafx.beans.binding.StringBinding runLabel() {
        return Bindings.createStringBinding(() -> {
            SessionState s = state.session.get();
            return s == SessionState.STOPPED || s == SessionState.RUNNING ? "Restart" : "Run";
        }, state.session);
    }

    private MenuItem item(String text, KeyCombination key, BooleanBinding disabled, EventHandler<ActionEvent> action) {
        MenuItem m = new MenuItem(text);
        if (key != null) {
            m.setAccelerator(key);
        }
        if (disabled != null) {
            m.disableProperty().bind(disabled);
        }
        m.setOnAction(action);
        return m;
    }

    /** A menu item whose key is handled by the scene filter (the accelerator is shown only as a hint). */
    private MenuItem fkey(String text, KeyCombination key, BooleanBinding disabled, Runnable action) {
        MenuItem m = new MenuItem(text);
        m.setAccelerator(key);
        m.disableProperty().bind(disabled);
        m.setOnAction(e -> action.run());
        keys.put(key, () -> {
            if (!m.isDisable()) {
                action.run();
            }
        });
        return m;
    }

    private Menu breakpointsMenu() {
        Menu m = new Menu("Breakpoints");
        Runnable rebuild = () -> {
            m.getItems().clear();
            if (state.breakpoints.isEmpty()) {
                MenuItem none = new MenuItem("(none)");
                none.setDisable(true);
                m.getItems().add(none);
            }
            for (Breakpoint bp : state.breakpoints) {
                Menu one = new Menu(bp.describe() + (bp.address().isPresent() ? "  " + controller.targetName(bp.address().getAsLong()) : ""));
                MenuItem goTo = new MenuItem("Go to");
                goTo.setDisable(bp.address().isEmpty());
                goTo.setOnAction(e -> controller.goTo(bp.address().getAsLong()));
                MenuItem del = new MenuItem("Remove");
                del.setOnAction(e -> controller.removeBreakpoint(bp));
                one.getItems().addAll(goTo, del);
                m.getItems().add(one);
            }
        };
        state.breakpoints.addListener((ListChangeListener<Breakpoint>) c -> rebuild.run());
        rebuild.run();
        return m;
    }

    private Menu bookmarksMenu() {
        Menu m = new Menu("Bookmarks");
        Runnable rebuild = () -> {
            m.getItems().clear();
            if (state.bookmarks.isEmpty()) {
                MenuItem none = new MenuItem("(none)");
                none.setDisable(true);
                m.getItems().add(none);
            }
            for (Long a : state.bookmarks) {
                MenuItem i = new MenuItem(Hex.addr(a) + "  " + controller.targetName(a));
                i.setOnAction(e -> controller.goTo(a));
                m.getItems().add(i);
            }
        };
        state.bookmarks.addListener((ListChangeListener<Long>) c -> rebuild.run());
        rebuild.run();
        return m;
    }

    private ToolBar toolBar() {
        Button open = button("Open", state.canOpen().not(), this::openFile);
        Button run = button("Run", state.canRun().not(), controller::runOrRestart);
        run.textProperty().bind(runLabel());
        HBox debugButtons = new HBox(4, run,
                button("Continue", state.canStep().not(), controller::cont),
                button("Pause", state.canPause().not(), controller::pause),
                button("Step Over", state.canStep().not(), controller::stepOver),
                button("Step Into", state.canStep().not(), controller::stepInto),
                button("Step Instr", state.canStep().not(), controller::stepInstruction),
                button("Step Out", state.canStep().not(), controller::stepOut),
                button("Stop", state.canStop().not(), controller::stop));
        // Tooltips do not show on disabled buttons, so the reason goes on their container.
        Tooltip why = new Tooltip();
        why.textProperty().bind(Bindings.createStringBinding(() -> {
            if (!state.gdbAvailable.get()) {
                return "Debugging is disabled: " + state.gdbProblem.get();
            }
            if (state.notRunnableReason.get() != null) {
                return state.notRunnableReason.get();
            }
            return "F5 Run/Restart, F8 Continue, F6 Pause, F10 Step Over, F11 Step Into, Shift+F11 Step Instruction, Shift+F8 Step Out, Shift+F5 Stop";
        }, state.gdbAvailable, state.gdbProblem, state.notRunnableReason));
        Tooltip.install(debugButtons, why);

        TextField args = new TextField();
        args.setPromptText("program arguments");
        args.setPrefColumnCount(18);
        args.textProperty().bindBidirectional(state.programArguments);
        args.setTooltip(new Tooltip("Arguments for the next Run. Quote arguments with spaces or quotes: \"two words\" \"it's\""));
        Button bp = button("Breakpoint...", state.binary.isNull(), this::addBreakpoint);
        return new ToolBar(open, new javafx.scene.control.Separator(), debugButtons,
                new javafx.scene.control.Separator(), new Label("Args:"), args, bp);
    }

    private static Button button(String text, BooleanBinding disabled, Runnable action) {
        Button b = new Button(text);
        b.disableProperty().bind(disabled);
        b.setOnAction(e -> action.run());
        b.setFocusTraversable(false);
        return b;
    }

    // ------------------------------------------------------------------ actions

    private void openFile() {
        if (state.loading.get()) {
            return;
        }
        FileChooser fc = new FileChooser();
        fc.setTitle("Open ELF binary");
        File init = lastDir;
        if (init == null) {
            Path samples = Path.of("samples", "build");
            init = Files.isDirectory(samples) ? samples.toAbsolutePath().toFile() : null;
        }
        if (init != null && init.isDirectory()) {
            fc.setInitialDirectory(init);
        }
        File f = fc.showOpenDialog(stage);
        if (f == null) {
            return;
        }
        lastDir = f.getParentFile();
        openChosen(f.toPath());
    }

    /**
     * Opens a file as if it was picked in File > Open: while debugging, first asks
     * "Stop the current debug session?".
     */
    public void openChosen(Path file) {
        if (state.loading.get()) {
            return;
        }
        if (state.session.get().isDebugging()
                && !Dialogs.confirm("Stop the current debug session?",
                "Opening another file stops the program being debugged.")) {
            return;
        }
        controller.open(file);
    }

    /** Opens a file passed on the command line. */
    public void openAtStartup(Path file) {
        controller.open(file);
    }

    private void loadSession() {
        FileChooser fc = new FileChooser();
        fc.setTitle("Load session");
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("BADE sessions", "*.json"));
        File dir = sessions.directory().toFile();
        if (dir.isDirectory()) {
            fc.setInitialDirectory(dir);
        }
        File f = fc.showOpenDialog(stage);
        if (f == null) {
            return;
        }
        if (state.session.get().isDebugging()
                && !Dialogs.confirm("Stop the current debug session?", "Loading a session stops the program being debugged.")) {
            return;
        }
        controller.loadSession(sessions, f.toPath(), new AppController.SessionPrompts() {
            @Override
            public Optional<Path> locateBinary(Path missing) {
                if (!Dialogs.confirm("Binary not found", missing + " no longer exists. Locate it?")) {
                    return Optional.empty();
                }
                FileChooser c = new FileChooser();
                c.setTitle("Locate " + missing.getFileName());
                File p = c.showOpenDialog(stage);
                return Optional.ofNullable(p).map(File::toPath);
            }

            @Override
            public void warn(String message) {
                Dialogs.warn("Binary changed", message);
            }
        });
    }

    private void addBreakpoint() {
        Dialogs.ask("Add breakpoint", "Function name, address (0x...) or file:line:", "")
                .ifPresent(controller::addBreakpoint);
    }

    private void goToAddress() {
        Long cur = state.currentAddress.get();
        Dialogs.ask("Go to address", "Static address (0x...) or function name:", cur == null ? "" : Hex.addr(cur))
                .ifPresent(t -> {
                    var a = Hex.parse(t);
                    if (a.isPresent()) {
                        controller.goTo(a.getAsLong());
                        return;
                    }
                    var sym = state.binary.get().symbolByName(t).filter(s -> !s.isUndefined());
                    if (sym.isPresent()) {
                        controller.goTo(sym.get().address());
                    } else {
                        state.status.set("No address or function named " + t);
                    }
                });
    }
}
