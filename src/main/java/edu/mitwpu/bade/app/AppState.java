package edu.mitwpu.bade.app;

import edu.mitwpu.bade.arch.ArchBackend;
import edu.mitwpu.bade.arch.ResolvedAddress;
import edu.mitwpu.bade.binary.ElfBinary;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.BooleanBinding;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

import java.nio.file.Path;

/**
 * Everything the views show. Read and written on the JavaFX thread only (the controller hands
 * results from background work over with {@code Platform.runLater}).
 *
 * <p>Every address here is a static (file virtual) address, except {@link #loadBase}, which is the
 * runtime offset the controller uses to convert.
 */
public final class AppState {
    // The open file
    public final ObjectProperty<ElfBinary> binary = new SimpleObjectProperty<>();
    /** Null when the architecture is unsupported. */
    public final ObjectProperty<ArchBackend> backend = new SimpleObjectProperty<>();
    /** Why disassembly is unavailable, or null. */
    public final StringProperty disassemblyProblem = new SimpleStringProperty();
    /** For example "Using objdump fallback", or null. */
    public final StringProperty disassemblerNotice = new SimpleStringProperty();
    /** Why the file cannot be run (shared library, object file, ...), or null. */
    public final StringProperty notRunnableReason = new SimpleStringProperty();
    public final BooleanProperty hasDebugInfo = new SimpleBooleanProperty();
    public final BooleanProperty loading = new SimpleBooleanProperty();

    // Debugger availability (checked once at startup)
    public final BooleanProperty gdbAvailable = new SimpleBooleanProperty(true);
    public final StringProperty gdbProblem = new SimpleStringProperty();

    // Navigation
    /** The address every view follows. Null before a file is open. */
    public final ObjectProperty<Long> currentAddress = new SimpleObjectProperty<>();
    /** {@link #currentAddress} resolved (section, function, source); filled in shortly after it changes. */
    public final ObjectProperty<ResolvedAddress> currentResolved = new SimpleObjectProperty<>();
    public final ObservableList<Long> bookmarks = FXCollections.observableArrayList();
    public final ObservableList<Breakpoint> breakpoints = FXCollections.observableArrayList();

    // Debug session
    public final ObjectProperty<SessionState> session = new SimpleObjectProperty<>(SessionState.NO_BINARY);
    /** Static address of the program counter while stopped, else null. */
    public final ObjectProperty<Long> pc = new SimpleObjectProperty<>();
    /** Runtime load base, once known for this run, else null. */
    public final ObjectProperty<Long> loadBase = new SimpleObjectProperty<>();
    /** The mapping (library) the PC is in when it is outside the binary, or null. */
    public final StringProperty pcMapping = new SimpleStringProperty();
    public final ObservableList<RegisterRow> registers = FXCollections.observableArrayList();
    public final ObservableList<FrameRow> frames = FXCollections.observableArrayList();
    public final BooleanProperty stackTruncated = new SimpleBooleanProperty();
    public final ObjectProperty<CrashReport> crash = new SimpleObjectProperty<>();
    /** Incremented on every stop, so views showing live memory refresh even at the same address. */
    public final IntegerProperty stopCount = new SimpleIntegerProperty();
    public final OutputBuffer output = new OutputBuffer();
    public final StringProperty programArguments = new SimpleStringProperty("");
    /** Text the program reads as stdin on the next Run (written to a temp file); empty = /dev/null. */
    public final StringProperty programInput = new SimpleStringProperty("");

    // Source files
    /** Directories the user chose with "Locate file..."; remembered for the app session. */
    public final ObservableList<Path> sourceDirs = FXCollections.observableArrayList();

    /** Short message for the status bar. */
    public final StringProperty status = new SimpleStringProperty("Open a file to begin (Ctrl+O)");

    // ------------------------------------------------------------------ bindings for buttons

    private BooleanBinding is(SessionState... states) {
        return Bindings.createBooleanBinding(() -> {
            SessionState s = session.get();
            for (SessionState x : states) {
                if (x == s) {
                    return true;
                }
            }
            return false;
        }, session);
    }

    /** The debugger can be used for the open file at all. */
    public BooleanBinding debuggable() {
        return binary.isNotNull().and(gdbAvailable).and(notRunnableReason.isNull()).and(backend.isNotNull());
    }

    public BooleanBinding canRun() {
        return debuggable().and(is(SessionState.IDLE, SessionState.STOPPED, SessionState.EXITED, SessionState.DEAD));
    }

    public BooleanBinding canStep() {
        return debuggable().and(is(SessionState.STOPPED));
    }

    public BooleanBinding canPause() {
        return debuggable().and(is(SessionState.RUNNING));
    }

    public BooleanBinding canStop() {
        return debuggable().and(is(SessionState.RUNNING, SessionState.STOPPED));
    }

    public BooleanBinding canOpen() {
        return loading.not();
    }

    public BooleanBinding isStopped() {
        return is(SessionState.STOPPED);
    }
}
