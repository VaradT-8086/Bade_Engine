package edu.mitwpu.bade.app;

import edu.mitwpu.bade.arch.ArchBackend;
import edu.mitwpu.bade.arch.ArchRegistry;
import edu.mitwpu.bade.arch.Disassembler;
import edu.mitwpu.bade.arch.DisassemblerUnavailableException;
import edu.mitwpu.bade.arch.FallbackDisassembler;
import edu.mitwpu.bade.arch.Instruction;
import edu.mitwpu.bade.arch.RegisterValue;
import edu.mitwpu.bade.arch.ResolvedAddress;
import edu.mitwpu.bade.arch.SourceLocation;
import edu.mitwpu.bade.arch.StackFrame;
import edu.mitwpu.bade.arch.UnsupportedArchException;
import edu.mitwpu.bade.binary.AddressTranslator;
import edu.mitwpu.bade.binary.ElfBinary;
import edu.mitwpu.bade.binary.ElfHeader;
import edu.mitwpu.bade.binary.Section;
import edu.mitwpu.bade.binary.Symbol;
import edu.mitwpu.bade.debug.DebugEvent;
import edu.mitwpu.bade.debug.DebugState;
import edu.mitwpu.bade.debug.DebuggerAdapter;
import edu.mitwpu.bade.debug.DebuggerException;
import edu.mitwpu.bade.debug.GdbMiDebugger;
import edu.mitwpu.bade.debug.ProgramInput;
import edu.mitwpu.bade.debug.StepOut;
import edu.mitwpu.bade.debug.StopReason;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Connects the modules to {@link AppState}. Public methods are called on the UI thread; slow work
 * runs through {@link Background}, and debugger events (which arrive on the debugger's own thread)
 * are handed to the UI thread through the {@code ui} executor.
 *
 * <p>The one address rule: runtime addresses from the debugger are converted to static
 * addresses here, with {@link AddressTranslator}, and nowhere else.
 */
public final class AppController {
    private static final Logger LOG = Logger.getLogger(AppController.class.getName());

    public static final int MAX_FRAMES = 200;
    static final int MAX_BLOCK_BYTES = 256 * 1024;
    static final int REGION_BYTES = 4096;
    static final int MEMORY_WINDOW = 256;
    static final int HEX_BYTES = 256;
    static final long MAX_SOURCE_BYTES = 16L * 1024 * 1024;
    private static final Pattern SIMPLE_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    /** Shows an error to the user (a dialog in the app; recorded in tests). Called on the UI thread. */
    @FunctionalInterface
    public interface ErrorSink {
        void error(String title, String message, Throwable cause);
    }

    /** Questions the controller asks the user while restoring a session. Called on the UI thread. */
    public interface SessionPrompts {
        /** The saved binary is missing; returns the file the user picked instead, if any. */
        Optional<Path> locateBinary(Path missing);

        void warn(String message);
    }

    private final AppState state;
    private final Modules modules;
    private final Executor ui;
    private final Background bg;
    private final ErrorSink errors;
    private final AddressTranslator translator = new AddressTranslator();
    private final AtomicLong generation = new AtomicLong();

    // The open file (written on the UI thread, read by background jobs)
    private volatile ElfBinary binary;
    private volatile ArchBackend backend;
    private volatile boolean pie;
    private volatile boolean disassemblyAvailable;

    // The debugger
    private final Object debuggerLock = new Object();
    private final Object inputLock = new Object();
    /** The temp file holding the Program input of the current run, or null. */
    private Path stdinFile;
    private volatile DebuggerAdapter debugger;
    private volatile List<String> debuggerArgs = List.of();
    private volatile boolean loadBaseKnown;
    private volatile boolean restarting;

    // Breakpoints: what the user wants (bpLock) and what GDB has (syncLock)
    private final Object bpLock = new Object();
    private final Map<String, Breakpoint> wanted = new LinkedHashMap<>();
    private final Object syncLock = new Object();
    private final Map<String, Integer> inserted = new HashMap<>();

    // Caches
    private final ConcurrentSkipListMap<Long, DisassemblyBlock> blocks = new ConcurrentSkipListMap<>(Long::compareUnsigned);
    private final Map<Path, SourceText> sources = new ConcurrentHashMap<>();
    private volatile CachedSection cachedSection;

    private record CachedSection(ElfBinary binary, Section section, byte[] data) {}

    // UI thread only
    private Map<String, Long> previousRegisters = Map.of();

    public AppController(AppState state, Modules modules, Executor ui, Background bg, ErrorSink errors) {
        this.state = Objects.requireNonNull(state);
        this.modules = Objects.requireNonNull(modules);
        this.ui = Objects.requireNonNull(ui);
        this.bg = Objects.requireNonNull(bg);
        this.errors = Objects.requireNonNull(errors);
    }

    public AppState state() {
        return state;
    }

    // ------------------------------------------------------------------ startup

    /** Checks once whether GDB can be started; disables debugging with a message if not. */
    public void checkDebugger() {
        bg.submit("check GDB", () -> modules.gdbCheck().get(), problem -> {
            state.gdbAvailable.set(problem.isEmpty());
            state.gdbProblem.set(problem.orElse(null));
            problem.ifPresent(p -> state.status.set(p + " (static analysis still works)"));
        }, e -> LOG.log(Level.WARNING, "GDB check failed", e));
    }

    // ------------------------------------------------------------------ opening files

    private record Loaded(ElfBinary binary, ArchBackend backend, String disassemblyProblem, String notice,
                          String notRunnable, boolean debugInfo) {}

    /**
     * Loads a file in the background. If debugging, the caller has already asked the user; the
     * debugger is closed first. On failure the previously open file stays open.
     */
    public void open(Path file) {
        open(file, loaded -> { });
    }

    private void open(Path file, Consumer<ElfBinary> after) {
        if (state.loading.get()) {
            return;
        }
        state.loading.set(true);
        state.status.set("Loading " + file + "...");
        boolean wasDebugging = debugger != null;
        bg.submit("open " + file, () -> {
            if (wasDebugging) {
                closeDebugger();
            }
            return analyze(file);
        }, loaded -> {
            state.loading.set(false);
            apply(loaded);
            after.accept(loaded.binary());
        }, e -> {
            state.loading.set(false);
            if (wasDebugging) {
                resetDebugView();
            }
            state.status.set("Could not open " + file.getFileName());
            reportError("Cannot open file", e);
        });
    }

    private Loaded analyze(Path file) throws Exception {
        ElfBinary b = modules.analyzer().load(file);
        ElfHeader h = b.header();
        ArchBackend be = null;
        String problem = null;
        String notice = null;
        try {
            be = modules.arch().forMachine(h.machine());
        } catch (UnsupportedArchException e) {
            problem = "Disassembly not available for " + ArchRegistry.machineName(h.machine());
        }
        if (be != null) {
            try (Disassembler d = be.newDisassembler()) {
                if (d instanceof FallbackDisassembler f) {
                    notice = f.notice();
                }
            } catch (DisassemblerUnavailableException e) {
                problem = e.getMessage();
            }
        }
        boolean debugInfo = b.sectionByName(".debug_info").isPresent() || b.sectionByName(".debug_line").isPresent();
        return new Loaded(b, be, problem, notice, notRunnableReason(h), debugInfo);
    }

    /** Why a file cannot be run, or null. Matches the debugger's own check. */
    static String notRunnableReason(ElfHeader h) {
        return switch (h.type()) {
            case ElfHeader.ET_EXEC -> null;
            case ElfHeader.ET_DYN -> h.isPie() || h.entry() != 0 ? null : "Shared library: cannot be run directly";
            case ElfHeader.ET_REL -> "Relocatable object: it cannot be run";
            default -> "This file cannot be run";
        };
    }

    private void apply(Loaded l) {
        ElfBinary b = l.binary();
        binary = b;
        backend = l.backend();
        pie = b.header().type() == ElfHeader.ET_DYN;
        disassemblyAvailable = l.disassemblyProblem() == null;
        translator.setLoadBase(0);
        loadBaseKnown = false;
        blocks.clear();
        sources.clear();
        cachedSection = null;
        synchronized (bpLock) {
            wanted.clear();
        }
        synchronized (syncLock) {
            inserted.clear();
        }
        generation.incrementAndGet();

        state.backend.set(l.backend());
        state.disassemblyProblem.set(l.disassemblyProblem());
        state.disassemblerNotice.set(l.notice());
        state.notRunnableReason.set(l.backend() == null ? l.disassemblyProblem() : l.notRunnable());
        state.hasDebugInfo.set(l.debugInfo());
        state.currentAddress.set(null);
        state.currentResolved.set(null);
        state.binary.set(b);   // last, so views see the file's other properties already set
        state.breakpoints.clear();
        state.bookmarks.clear();
        state.output.clear();
        resetDebugView();
        state.crash.set(null);
        state.session.set(SessionState.IDLE);

        StringBuilder msg = new StringBuilder("Loaded " + b.path().getFileName());
        if (!b.warnings().isEmpty()) {
            msg.append(" with ").append(b.warnings().size()).append(" warning(s)");
        }
        if (l.notRunnable() != null) {
            msg.append(". ").append(l.notRunnable());
        }
        state.status.set(msg.toString());
        goTo(initialAddress(b));
    }

    private static long initialAddress(ElfBinary b) {
        Optional<Symbol> main = b.symbolByName("main").filter(s -> !s.isUndefined() && s.isFunction());
        if (main.isPresent()) {
            return main.get().address();
        }
        long entry = b.header().entry();
        if (b.sectionAt(entry).isPresent() || b.functions().isEmpty()) {
            return entry;
        }
        return b.functions().get(0).address();
    }

    private void resetDebugView() {
        state.pc.set(null);
        state.loadBase.set(null);
        state.pcMapping.set(null);
        state.registers.clear();
        state.frames.clear();
        state.stackTruncated.set(false);
        previousRegisters = Map.of();
        if (state.binary.get() != null) {
            state.session.set(SessionState.IDLE);
        }
    }

    // ------------------------------------------------------------------ navigation

    /** Makes {@code staticAddress} the current address; every view follows it. */
    public void goTo(long staticAddress) {
        ElfBinary b = binary;
        if (b == null) {
            return;
        }
        Long cur = state.currentAddress.get();
        if (cur != null && cur == staticAddress) {
            return;
        }
        state.currentAddress.set(staticAddress);
        bg.submit("resolve", () -> b.resolve(staticAddress), r -> {
            Long now = state.currentAddress.get();
            if (binary == b && now != null && now == staticAddress) {
                state.currentResolved.set(r);
            }
        }, e -> LOG.log(Level.WARNING, "resolve failed", e));
    }

    /** Navigates to a runtime address (for example a register value), if it lies inside the file. */
    public boolean goToRuntime(long runtimeAddress) {
        ElfBinary b = binary;
        if (b == null) {
            return false;
        }
        long s = translator.toStatic(runtimeAddress);
        if (b.sectionAt(s).isEmpty()) {
            state.status.set(Hex.addr(runtimeAddress) + " is not inside " + b.path().getFileName());
            return false;
        }
        goTo(s);
        return true;
    }

    public void toggleBookmark() {
        Long cur = state.currentAddress.get();
        if (cur == null) {
            return;
        }
        if (state.bookmarks.remove(cur)) {
            state.status.set("Bookmark removed at " + Hex.addr(cur));
        } else {
            state.bookmarks.add(cur);
            state.status.set("Bookmark added at " + Hex.addr(cur));
        }
    }

    // ------------------------------------------------------------------ breakpoints

    public boolean hasBreakpointAt(long staticAddress) {
        String key = Breakpoint.at(staticAddress).key();
        return state.breakpoints.stream().anyMatch(b -> b.key().equals(key));
    }

    public void toggleBreakpoint(long staticAddress) {
        if (binary == null) {
            return;
        }
        Breakpoint bp = Breakpoint.at(staticAddress);
        if (hasBreakpointAt(staticAddress)) {
            removeBreakpoint(bp);
        } else {
            addBreakpoint(bp);
        }
    }

    /**
     * Adds a breakpoint from text: an address ({@code 0x1139}), a function name in the file, or a
     * location for GDB to resolve ({@code factorial.c:7}).
     */
    public void addBreakpoint(String text) {
        ElfBinary b = binary;
        if (b == null || text == null || text.isBlank()) {
            return;
        }
        String t = text.trim();
        OptionalLong addr = Hex.parse(t);
        if (addr.isPresent()) {
            addBreakpoint(Breakpoint.at(addr.getAsLong()));
            return;
        }
        Optional<Symbol> fn = b.symbolByName(t).filter(s -> s.isFunction() && !s.isUndefined());
        if (fn.isPresent()) {
            addBreakpoint(Breakpoint.at(fn.get().address()));
        } else {
            addBreakpoint(Breakpoint.location(t));
        }
    }

    private void addBreakpoint(Breakpoint bp) {
        if (state.breakpoints.stream().anyMatch(x -> x.key().equals(bp.key()))) {
            return;
        }
        synchronized (bpLock) {
            wanted.put(bp.key(), bp);
        }
        state.breakpoints.add(bp);
        state.status.set("Breakpoint at " + bp.describe());
        requestSync();
    }

    public void removeBreakpoint(Breakpoint bp) {
        synchronized (bpLock) {
            wanted.remove(bp.key());
        }
        state.breakpoints.removeIf(x -> x.key().equals(bp.key()));
        state.status.set("Breakpoint removed at " + bp.describe());
        requestSync();
    }

    private void requestSync() {
        DebuggerAdapter d = debugger;
        if (d == null) {
            return;   // applied when the debugger starts
        }
        if (state.session.get() == SessionState.RUNNING) {
            state.status.set("Breakpoints will be updated when the program pauses");
            return;
        }
        bg.submit("breakpoints", () -> {
            syncBreakpoints(d);
            return null;
        }, x -> { }, e -> reportError("Breakpoint", e));
    }

    /** Brings GDB's breakpoints in line with {@link #wanted}. Background thread. */
    private void syncBreakpoints(DebuggerAdapter d) {
        List<Map.Entry<Breakpoint, DebuggerException>> failed = new ArrayList<>();
        synchronized (syncLock) {
            if (d != debugger || !canEditBreakpoints(d.state())) {
                return;
            }
            Map<String, Breakpoint> want;
            synchronized (bpLock) {
                want = new LinkedHashMap<>(wanted);
            }
            for (Iterator<Map.Entry<String, Integer>> it = inserted.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<String, Integer> e = it.next();
                if (!want.containsKey(e.getKey())) {
                    try {
                        d.removeBreakpoint(e.getValue());
                    } catch (DebuggerException ex) {
                        LOG.log(Level.INFO, "Could not remove breakpoint " + e.getValue(), ex);
                    }
                    it.remove();
                }
            }
            for (Breakpoint bp : want.values()) {
                if (inserted.containsKey(bp.key())) {
                    continue;
                }
                Optional<String> loc = gdbLocation(bp);
                if (loc.isEmpty()) {
                    continue;   // PIE address without a symbol: set once the load base is known
                }
                try {
                    inserted.put(bp.key(), d.insertBreakpoint(loc.get()));
                } catch (DebuggerException e) {
                    if (canEditBreakpoints(d.state())) {
                        failed.add(Map.entry(bp, e));
                    }
                }
            }
        }
        for (Map.Entry<Breakpoint, DebuggerException> f : failed) {
            Breakpoint bp = f.getKey();
            synchronized (bpLock) {
                wanted.remove(bp.key());
            }
            ui.execute(() -> {
                state.breakpoints.removeIf(x -> x.key().equals(bp.key()));
                errors.error("Breakpoint not set",
                        "Could not set a breakpoint at " + bp.describe() + ":\n" + f.getValue().getMessage(), f.getValue());
            });
        }
    }

    private static boolean canEditBreakpoints(DebugState s) {
        return s == DebugState.READY || s == DebugState.STOPPED || s == DebugState.EXITED;
    }

    /** The location string GDB gets for a breakpoint, or empty if it cannot be expressed yet. */
    Optional<String> gdbLocation(Breakpoint bp) {
        if (bp.location().isPresent()) {
            return bp.location();
        }
        long a = bp.address().getAsLong();
        if (loadBaseKnown || !pie) {
            return Optional.of("*" + Hex.addr(translator.toRuntime(a)));
        }
        ElfBinary b = binary;
        Optional<Symbol> sym = b == null ? Optional.empty() : b.symbolAt(a);
        if (sym.isPresent()) {
            String name = sym.get().name();
            String expr = SIMPLE_NAME.matcher(name).matches() ? name : "'" + name.replace("'", "") + "'";
            long off = a - sym.get().address();
            return Optional.of("*" + expr + (off != 0 ? "+" + off : ""));
        }
        return Optional.empty();
    }

    // ------------------------------------------------------------------ debugger lifecycle

    private DebuggerAdapter ensureDebugger(List<String> args) throws DebuggerException {
        synchronized (debuggerLock) {
            DebuggerAdapter d = debugger;
            if (d != null && d.state() != DebugState.DEAD && d.state() != DebugState.NOT_STARTED) {
                boolean idle = d.state() == DebugState.READY || d.state() == DebugState.EXITED;
                if (!idle || args.equals(debuggerArgs)) {
                    return d;
                }
            }
            if (d != null) {
                debugger = null;
                d.close();
            }
            ElfBinary b = binary;
            if (b == null) {
                throw new DebuggerException("No file is open");
            }
            DebuggerAdapter nd = modules.debuggers().apply(backend);
            nd.addListener(ev -> onDebugEvent(nd, ev));
            synchronized (syncLock) {
                inserted.clear();
            }
            loadBaseKnown = false;
            translator.setLoadBase(0);
            debugger = nd;
            debuggerArgs = args;
            try {
                nd.start(b.path(), args);
            } catch (DebuggerException | RuntimeException e) {
                debugger = null;
                nd.close();
                throw e;
            }
            return nd;
        }
    }

    /**
     * Writes the Program input text to a new temp file (owner-only permissions) and makes it the
     * program's stdin for this run; empty text means /dev/null. The previous run's file is deleted.
     * Background thread.
     */
    private void applyInput(DebuggerAdapter d, String text) throws DebuggerException {
        if (!(d instanceof ProgramInput pi)) {
            if (!text.isEmpty()) {
                LOG.warning("This debugger cannot redirect stdin; the program input is ignored");
            }
            return;
        }
        Path file = null;
        if (!text.isEmpty()) {
            try {
                file = Files.createTempFile("bade-stdin-", ".txt");
                file.toFile().deleteOnExit();
                Files.writeString(file, text, StandardCharsets.UTF_8);
            } catch (IOException e) {
                deleteQuietly(file);
                throw new DebuggerException("Cannot write the program input to a temporary file: " + e.getMessage(), e);
            }
        }
        Path old;
        synchronized (inputLock) {
            old = stdinFile;
            stdinFile = file;
        }
        pi.setStdin(Optional.ofNullable(file));
        if (old != null && !old.equals(file)) {
            deleteQuietly(old);
        }
    }

    private static void deleteQuietly(Path p) {
        if (p == null) {
            return;
        }
        try {
            Files.deleteIfExists(p);
        } catch (IOException e) {
            LOG.log(Level.FINE, "Could not delete " + p, e);
        }
    }

    private void closeDebugger() {
        DebuggerAdapter d;
        synchronized (debuggerLock) {
            d = debugger;
            debugger = null;
        }
        if (d != null) {
            d.close();
        }
        generation.incrementAndGet();
    }

    /** For tests and diagnostics. */
    DebuggerAdapter debugger() {
        return debugger;
    }

    // ------------------------------------------------------------------ debug actions

    /** Run, or Restart when paused/running (kill then run). Also restarts a dead debugger. */
    public void runOrRestart() {
        SessionState s = state.session.get();
        if (!checkDebuggable("run")) {
            return;
        }
        if (s == SessionState.STARTING) {
            return;
        }
        List<String> args;
        try {
            args = ArgsParser.split(state.programArguments.get());
        } catch (IllegalArgumentException e) {
            errors.error("Program arguments", e.getMessage(), null);
            return;
        }
        String input = state.programInput.get() == null ? "" : state.programInput.get();
        long gen = generation.incrementAndGet();
        state.session.set(SessionState.STARTING);
        state.crash.set(null);
        state.pc.set(null);
        previousRegisters = Map.of();
        state.status.set(s == SessionState.STOPPED || s == SessionState.RUNNING ? "Restarting..." : "Starting...");
        bg.submit("run", () -> {
            DebuggerAdapter d = ensureDebugger(args);
            DebugState ds = d.state();
            if (ds == DebugState.STOPPED || ds == DebugState.RUNNING) {
                restarting = true;
                try {
                    d.kill();
                } finally {
                    restarting = false;
                }
            }
            applyInput(d, input);
            syncBreakpoints(d);
            d.run();
            return d;
        }, d -> {
            // RUNNING comes from the adapter's Running event; stops and exits from their own events.
            // Only an adapter that is still idle after run() (nothing happened) is reflected here.
            if (generation.get() == gen && state.session.get() == SessionState.STARTING
                    && d.state() != DebugState.RUNNING && d.state() != DebugState.STOPPED) {
                state.session.set(SessionState.of(d.state()));
            }
        }, e -> {
            refreshSession();
            reportError("Cannot run the program", e);
        });
    }

    public void cont() {
        resume("continue", DebuggerAdapter::cont);
    }

    public void stepOver() {
        resume("step over", DebuggerAdapter::stepOver);
    }

    public void stepInto() {
        resume("step into", DebuggerAdapter::stepInto);
    }

    public void stepInstruction() {
        resume("step one instruction", DebuggerAdapter::stepInstruction);
    }

    /**
     * Step Out (GDB's finish): runs until the current function returns and pauses in the caller.
     * In the outermost frame the program stays paused and the status bar says to use Continue.
     */
    public void stepOut() {
        resume("step out", d -> {
            if (!(d instanceof StepOut so)) {
                throw new DebuggerException("This debugger cannot step out");
            }
            so.stepOut();
        });
    }

    @FunctionalInterface
    private interface DebugAction {
        void run(DebuggerAdapter d) throws DebuggerException;
    }

    private void resume(String what, DebugAction action) {
        DebuggerAdapter d = debugger;
        if (!checkDebuggable(what)) {
            return;
        }
        if (d == null || state.session.get() != SessionState.STOPPED) {
            state.status.set("Cannot " + what + ": the program is not paused");
            return;
        }
        long gen = generation.incrementAndGet();
        // Busy until the adapter reports Running (or the command fails), so nothing else is clicked.
        state.session.set(SessionState.STARTING);
        bg.submit(what, () -> {
            action.run(d);
            return null;
        }, x -> {
            if (generation.get() == gen && state.session.get() == SessionState.STARTING
                    && d.state() != DebugState.RUNNING) {
                refreshSession();   // the command returned but the program did not resume
            }
        }, e -> {
            if (generation.get() == gen || state.session.get() == SessionState.STARTING) {
                refreshSession();
            }
            if (unwrap(e) instanceof StepOut.OutermostFrameException) {
                LOG.info("Step out refused in the outermost frame");
                state.status.set(StepOut.OUTERMOST);   // not an error: the program is still paused
                return;
            }
            reportError("Cannot " + what, e);
        });
    }

    public void pause() {
        DebuggerAdapter d = debugger;
        if (d == null || state.session.get() != SessionState.RUNNING) {
            state.status.set("Cannot pause: the program is not running");
            return;
        }
        state.status.set("Pausing...");
        bg.submit("pause", () -> {
            if (d.state() == DebugState.RUNNING) {
                d.interrupt();
            }
            return null;
        }, x -> { }, e -> reportError("Cannot pause", e));
    }

    public void stop() {
        DebuggerAdapter d = debugger;
        SessionState s = state.session.get();
        if (d == null || (s != SessionState.RUNNING && s != SessionState.STOPPED)) {
            state.status.set("Cannot stop: the program is not running");
            return;
        }
        state.status.set("Stopping...");
        bg.submit("stop", () -> {
            d.kill();
            return null;
        }, x -> { }, e -> {
            refreshSession();
            reportError("Cannot stop the program", e);
        });
    }

    /** Throws away the debugger (for example after GDB died); the next Run starts a new one. */
    public void restartDebugger() {
        state.status.set("Restarting the debugger...");
        bg.submit("restart debugger", () -> {
            closeDebugger();
            return null;
        }, x -> {
            resetDebugView();
            state.status.set("Debugger restarted. Press Run to start the program.");
        }, e -> reportError("Restart debugger", e));
    }

    private boolean checkDebuggable(String what) {
        if (binary == null) {
            state.status.set("Cannot " + what + ": no file is open");
            return false;
        }
        if (!state.gdbAvailable.get()) {
            state.status.set("Cannot " + what + ": " + state.gdbProblem.get());
            return false;
        }
        String reason = state.notRunnableReason.get();
        if (reason != null) {
            state.status.set("Cannot " + what + ": " + reason);
            return false;
        }
        return true;
    }

    private void refreshSession() {
        DebuggerAdapter d = debugger;
        if (binary == null) {
            state.session.set(SessionState.NO_BINARY);
        } else if (d == null) {
            state.session.set(SessionState.IDLE);
        } else {
            state.session.set(SessionState.of(d.state()));
        }
    }

    // ------------------------------------------------------------------ debug events

    /** Debugger thread. */
    private void onDebugEvent(DebuggerAdapter source, DebugEvent event) {
        if (source != debugger) {
            return;
        }
        if (event instanceof DebugEvent.Stopped s) {
            long gen = generation.incrementAndGet();
            bg.submit("stop", () -> snapshot(source, s), snap -> {
                if (generation.get() == gen && source == debugger) {
                    applyStop(snap);
                }
            }, e -> {
                LOG.log(Level.WARNING, "Could not read the program state after a stop", e);
                if (generation.get() == gen) {
                    state.session.set(SessionState.STOPPED);
                    state.status.set("Paused (could not read the program state: " + e.getMessage() + ")");
                }
            });
        } else if (event instanceof DebugEvent.Running) {
            generation.incrementAndGet();
            ui.execute(() -> {
                if (source == debugger && state.session.get() != SessionState.DEAD) {
                    state.session.set(SessionState.RUNNING);
                    state.status.set("Running");
                }
            });
        } else if (event instanceof DebugEvent.Exited x) {
            generation.incrementAndGet();
            boolean quiet = restarting;
            ui.execute(() -> {
                if (source != debugger) {
                    return;
                }
                String msg = x.exitCode().isPresent()
                        ? "Program exited with code " + x.exitCode().getAsInt()
                        : "Program terminated";
                state.output.appendLine("[" + msg + "]");
                state.pc.set(null);
                state.pcMapping.set(null);
                state.frames.clear();
                state.registers.clear();   // no process: last stop's values would be stale
                previousRegisters = Map.of();
                state.stackTruncated.set(false);
                if (!quiet) {
                    state.session.set(SessionState.EXITED);
                    state.status.set(msg);
                }
            });
        } else if (event instanceof DebugEvent.Output o) {
            ui.execute(() -> state.output.append(o.text()));
        } else if (event instanceof DebugEvent.Error err) {
            if (err.fatal()) {
                generation.incrementAndGet();
            }
            ui.execute(() -> {
                if (source != debugger) {
                    return;
                }
                state.output.appendLine("[debugger] " + err.message());
                state.status.set(err.message());
                if (err.fatal()) {
                    state.session.set(SessionState.DEAD);
                    state.pc.set(null);
                    state.frames.clear();
                    errors.error("Debugger stopped", err.message()
                            + "\n\nPress Run (or Debug > Restart Debugger) to start a new debugger.", null);
                } else if (GdbMiDebugger.PTRACE_BLOCKED.equals(err.message())) {
                    errors.error("Debugging not allowed", err.message(), null);
                }
            });
        }
    }

    /** Background thread: fetches everything for one stop. */
    private StopSnapshot snapshot(DebuggerAdapter d, DebugEvent.Stopped s) {
        ElfBinary b = binary;
        Optional<Long> base;
        if (!pie) {
            translator.setLoadBase(0);
            loadBaseKnown = true;
            base = Optional.of(0L);
        } else {
            OptionalLong lb = d.loadBase();
            if (lb.isPresent()) {
                translator.setLoadBase(lb.getAsLong());
                loadBaseKnown = true;
                base = Optional.of(lb.getAsLong());
            } else {
                LOG.warning("Load base unknown; static addresses may be wrong");
                base = Optional.empty();
            }
        }
        long spc = translator.toStatic(s.pc());
        boolean inside = b.sectionAt(spc).isPresent();

        List<RegisterValue> regs = List.of();
        try {
            regs = d.readRegisters();
        } catch (DebuggerException e) {
            LOG.log(Level.INFO, "Could not read registers", e);
        }
        List<FrameRow> frames = new ArrayList<>();
        boolean truncated = false;
        try {
            for (StackFrame f : d.backtrace(MAX_FRAMES)) {
                long fs = translator.toStatic(f.address());
                frames.add(new FrameRow(f.level(), fs, f.function(), f.source(), b.sectionAt(fs).isPresent()));
            }
            truncated = d instanceof GdbMiDebugger g && g.lastBacktraceTruncated();
        } catch (DebuggerException e) {
            LOG.log(Level.INFO, "Could not read the call stack", e);
        }
        Optional<String> mapping = Optional.empty();
        if (!inside && d instanceof GdbMiDebugger g) {
            mapping = g.mappingAt(s.pc());
        }
        ResolvedAddress res;
        if (inside) {
            res = b.resolve(spc);
        } else {
            String fn = frames.isEmpty() ? "?" : frames.get(0).function();
            res = new ResolvedAddress(spc, "?", fn == null ? "?" : fn, 0, -1, Optional.empty());
        }
        if (s.source().isPresent()) {
            res = new ResolvedAddress(res.address(), res.section(), res.function(), res.offsetInFunction(),
                    res.fileOffset(), s.source());
        }
        Optional<CrashReport> crash = Optional.empty();
        if (s.reason() == StopReason.SIGNAL) {
            String sig = s.signal().orElse("unknown signal");
            String fn = res.function().equals("?") && !frames.isEmpty() ? frames.get(0).function() : res.function();
            crash = Optional.of(new CrashReport(sig, CrashReport.describe(sig), spc, inside, fn,
                    instructionAt(d, s.pc(), spc), res.source(), frames, truncated));
        }
        syncBreakpoints(d);
        return new StopSnapshot(s.reason(), s.signal(), spc, inside, base, regs, frames, truncated, mapping, res, crash);
    }

    /** Disassembles the one instruction at the PC, from process memory. */
    private Optional<String> instructionAt(DebuggerAdapter d, long runtimePc, long staticPc) {
        ArchBackend be = backend;
        if (be == null || !disassemblyAvailable) {
            return Optional.empty();
        }
        try (Disassembler dis = be.newDisassembler()) {
            byte[] mem = d.readMemory(runtimePc, 16);
            List<Instruction> ins = dis.disassemble(mem, staticPc);
            if (!ins.isEmpty()) {
                Instruction i = ins.get(0);
                return Optional.of(Hex.addr(i.address()) + ":  " + Hex.bytes(i.bytes()) + "   "
                        + i.mnemonic() + (i.operands().isEmpty() ? "" : " " + i.operands()));
            }
        } catch (DebuggerException | DisassemblerUnavailableException | RuntimeException e) {
            LOG.log(Level.INFO, "Could not disassemble the faulting instruction", e);
        }
        return Optional.empty();
    }

    private void applyStop(StopSnapshot snap) {
        state.session.set(SessionState.STOPPED);
        state.pc.set(snap.staticPc());
        state.loadBase.set(snap.loadBase().orElse(null));
        state.pcMapping.set(snap.mapping().orElse(snap.pcInsideBinary() ? null : "outside the binary"));

        List<RegisterRow> rows = new ArrayList<>();
        Map<String, Long> now = new HashMap<>();
        for (RegisterValue r : snap.registers()) {
            Long prev = previousRegisters.get(r.name());
            rows.add(new RegisterRow(r.name(), r.value(), prev != null && prev != r.value()));
            now.put(r.name(), r.value());
        }
        previousRegisters = now;
        state.registers.setAll(rows);
        state.frames.setAll(snap.frames());
        state.stackTruncated.set(snap.stackTruncated());
        snap.crash().ifPresent(state.crash::set);
        state.stopCount.set(state.stopCount.get() + 1);

        state.currentAddress.set(snap.staticPc());
        state.currentResolved.set(snap.resolved());
        state.status.set(stopMessage(snap));
    }

    private static String stopMessage(StopSnapshot snap) {
        ResolvedAddress r = snap.resolved();
        String where = (r.function().equals("?") ? Hex.addr(snap.staticPc()) : r.function())
                + r.source().map(s -> " (" + FrameRow.fileName(s.file()) + ":" + s.line() + ")").orElse("");
        return switch (snap.reason()) {
            case BREAKPOINT -> "Paused at a breakpoint in " + where;
            case STEP -> "Paused in " + where;
            case SIGNAL -> "Stopped by " + snap.signal().orElse("a signal") + " in " + where;
            case INTERRUPTED -> "Paused (interrupted) in " + where;
            case OTHER -> "Paused in " + where;
        };
    }

    // ------------------------------------------------------------------ disassembly

    /**
     * Delivers (on the UI thread) the disassembly of the function or region containing
     * {@code staticAddress}. Produced on demand per function and cached.
     */
    public void disassemble(long staticAddress, Consumer<DisassemblyBlock> callback) {
        ElfBinary b = binary;
        if (b == null) {
            return;
        }
        String problem = state.disassemblyProblem.get();
        if (problem != null) {
            callback.accept(DisassemblyBlock.error(staticAddress, problem));
            return;
        }
        Map.Entry<Long, DisassemblyBlock> e = blocks.floorEntry(staticAddress);
        if (e != null && e.getValue().contains(staticAddress)) {
            callback.accept(e.getValue());
            return;
        }
        DebuggerAdapter d = debugger;
        bg.submit("disassemble", () -> buildBlock(b, d, staticAddress), blk -> {
            if (binary != b) {
                return;
            }
            if (!blk.fromMemory() && blk.error().isEmpty()) {
                blocks.put(blk.start(), blk);
            }
            callback.accept(blk);
        }, ex -> callback.accept(DisassemblyBlock.error(staticAddress, "Disassembly failed: " + message(ex))));
    }

    DisassemblyBlock buildBlock(ElfBinary b, DebuggerAdapter d, long addr) throws DisassemblerUnavailableException {
        Optional<Section> sec = b.sectionAt(addr);
        if (sec.isPresent() && sec.get().isExecutable() && !sec.get().isNoBits()) {
            Section s = sec.get();
            long secEnd = s.addr() + s.size();
            Optional<Symbol> fn = b.symbolAt(addr);
            long start;
            long end;
            String title;
            if (fn.isPresent() && s.contains(fn.get().address())) {
                Symbol f = fn.get();
                start = f.address();
                end = f.size() > 0 ? f.address() + f.size() : Math.min(secEnd, start + REGION_BYTES);
                title = f.name();
            } else {
                start = addr - s.addr() <= REGION_BYTES ? s.addr() : addr;
                end = nextFunctionAfter(b, addr).orElse(secEnd);
                title = s.name() + " (no symbol)";
            }
            end = Math.min(end, secEnd);
            if (Long.compareUnsigned(addr, end) >= 0) {
                end = Math.min(secEnd, addr + REGION_BYTES);
            }
            boolean truncated = false;
            if (end - start > MAX_BLOCK_BYTES) {
                if (addr - start >= MAX_BLOCK_BYTES) {
                    start = addr;
                }
                end = start + MAX_BLOCK_BYTES;
                truncated = true;
            }
            byte[] data = sectionData(b, s);
            if (data.length == 0) {
                return DisassemblyBlock.error(addr, "The bytes of " + s.name() + " are not available"
                        + (s.bad() ? " (the section lies past the end of the file)" : ""));
            }
            long from = start - s.addr();
            long to = Math.min(end - s.addr(), data.length);
            if (from < 0 || from >= to) {
                return DisassemblyBlock.error(addr, "No bytes at " + Hex.addr(addr));
            }
            byte[] code = java.util.Arrays.copyOfRange(data, (int) from, (int) to);
            try (Disassembler dis = backend.newDisassembler()) {
                return new DisassemblyBlock(start, start + code.length, title, dis.disassemble(code, start),
                        false, truncated, Optional.empty());
            }
        }
        if (d != null && d.state() == DebugState.STOPPED) {
            long runtime = translator.toRuntime(addr);
            try {
                byte[] mem = d.readMemory(runtime, MEMORY_WINDOW);
                Optional<String> where = d instanceof GdbMiDebugger g ? g.mappingAt(runtime) : Optional.empty();
                try (Disassembler dis = backend.newDisassembler()) {
                    String title = "No symbol: memory at runtime " + Hex.addr(runtime)
                            + where.map(w -> " in " + w).orElse("");
                    return new DisassemblyBlock(addr, addr + mem.length, title, dis.disassemble(mem, addr),
                            true, false, Optional.empty());
                }
            } catch (DebuggerException e) {
                return DisassemblyBlock.error(addr, "Cannot read memory at runtime " + Hex.addr(runtime) + ": " + e.getMessage());
            }
        }
        if (sec.isPresent()) {
            return DisassemblyBlock.error(addr, Hex.addr(addr) + " is in " + sec.get().name() + ", which is not code");
        }
        return DisassemblyBlock.error(addr, Hex.addr(addr) + " is not inside any section of the file");
    }

    private static OptionalLong nextFunctionAfter(ElfBinary b, long addr) {
        for (Symbol f : b.functions()) {
            if (Long.compareUnsigned(f.address(), addr) > 0) {
                return OptionalLong.of(f.address());
            }
        }
        return OptionalLong.empty();
    }

    private byte[] sectionData(ElfBinary b, Section s) {
        CachedSection c = cachedSection;
        if (c != null && c.binary() == b && c.section().equals(s)) {
            return c.data();
        }
        byte[] data = b.sectionBytes(s);
        cachedSection = new CachedSection(b, s, data);
        return data;
    }

    /** Name for a branch target: {@code factorial}, {@code main+0x1c}, or {@code .plt.sec}. */
    public String targetName(long staticAddress) {
        ElfBinary b = binary;
        if (b == null) {
            return "";
        }
        Optional<Symbol> s = b.symbolAt(staticAddress);
        if (s.isPresent()) {
            long off = staticAddress - s.get().address();
            return s.get().name() + (off == 0 ? "" : "+" + Hex.addr(off));
        }
        return b.sectionAt(staticAddress).map(sec -> "<" + sec.name() + ">").orElse("");
    }

    // ------------------------------------------------------------------ hex

    /** Bytes at the address: process memory while paused, otherwise the file's bytes. */
    public void readHex(long staticAddress, Consumer<HexBlock> callback) {
        ElfBinary b = binary;
        if (b == null) {
            return;
        }
        DebuggerAdapter d = debugger;
        boolean live = d != null && state.session.get() == SessionState.STOPPED;
        bg.submit("hex", () -> {
            if (live && d.state() == DebugState.STOPPED) {
                try {
                    byte[] mem = d.readMemory(translator.toRuntime(staticAddress), HEX_BYTES);
                    return new HexBlock(staticAddress, mem, true, Optional.empty());
                } catch (DebuggerException e) {
                    LOG.log(Level.FINE, "Memory read failed; showing file bytes", e);
                }
            }
            Optional<Section> sec = b.sectionAt(staticAddress);
            if (sec.isEmpty()) {
                return new HexBlock(staticAddress, new byte[0], false,
                        Optional.of("No file bytes at " + Hex.addr(staticAddress) + " (not inside a section)"));
            }
            Section s = sec.get();
            if (s.isNoBits()) {
                return new HexBlock(staticAddress, new byte[0], false,
                        Optional.of(s.name() + " takes no space in the file; its bytes exist only at run time"));
            }
            byte[] data = sectionData(b, s);
            long from = staticAddress - s.addr();
            if (from < 0 || from >= data.length) {
                return new HexBlock(staticAddress, new byte[0], false, Optional.of("The bytes of " + s.name() + " are not available"));
            }
            int len = (int) Math.min(HEX_BYTES, data.length - from);
            return new HexBlock(staticAddress, java.util.Arrays.copyOfRange(data, (int) from, (int) from + len), false, Optional.empty());
        }, callback, e -> callback.accept(new HexBlock(staticAddress, new byte[0], false, Optional.of(message(e)))));
    }

    // ------------------------------------------------------------------ source

    /** Reads the source file for a location, looking in the recorded path, then next to the binary and in chosen folders. */
    public void loadSource(SourceLocation loc, Consumer<SourceText> callback) {
        ElfBinary b = binary;
        if (b == null) {
            return;
        }
        List<Path> dirs = List.copyOf(state.sourceDirs);
        bg.submit("source", () -> findSource(b, loc.file(), dirs), callback,
                e -> callback.accept(new SourceText(loc.file(), Optional.empty(), List.of(), Optional.of(message(e)))));
    }

    private SourceText findSource(ElfBinary b, String requested, List<Path> dirs) {
        List<Path> candidates = new ArrayList<>();
        Path req;
        try {
            req = Path.of(requested);
        } catch (RuntimeException e) {
            return new SourceText(requested, Optional.empty(), List.of(), Optional.of("Invalid path"));
        }
        Path parent = b.path().toAbsolutePath().getParent();
        if (req.isAbsolute()) {
            candidates.add(req);
        } else if (parent != null) {
            candidates.add(parent.resolve(req));
        }
        Path name = req.getFileName();
        for (Path dir : dirs) {
            if (!req.isAbsolute()) {
                candidates.add(dir.resolve(req));
            }
            if (name != null) {
                candidates.add(dir.resolve(name));
            }
        }
        if (parent != null && name != null) {
            candidates.add(parent.resolve(name));
        }
        for (Path c : candidates) {
            Path p = c.normalize();
            SourceText cached = sources.get(p);
            if (cached != null) {
                return new SourceText(requested, cached.found(), cached.lines(), Optional.empty());
            }
            try {
                if (!Files.isRegularFile(p) || !Files.isReadable(p)) {
                    continue;
                }
                if (Files.size(p) > MAX_SOURCE_BYTES) {
                    return new SourceText(requested, Optional.of(p), List.of(), Optional.of("Source file too large to show: " + p));
                }
                String text = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
                SourceText st = new SourceText(requested, Optional.of(p), List.of(text.split("\r?\n", -1)), Optional.empty());
                sources.put(p, st);
                return st;
            } catch (IOException | SecurityException e) {
                LOG.log(Level.FINE, "Cannot read source " + p, e);
            }
        }
        return new SourceText(requested, Optional.empty(), List.of(), Optional.of("Source not available: " + requested));
    }

    public void addSourceDirectory(Path dir) {
        if (dir != null && !state.sourceDirs.contains(dir)) {
            state.sourceDirs.add(0, dir);
        }
    }

    // ------------------------------------------------------------------ sessions (FR8)

    /** Saves breakpoints, bookmarks and the current address for the open file. */
    public void saveSession(SessionStore store) {
        ElfBinary b = binary;
        if (b == null) {
            state.status.set("Open a file first");
            return;
        }
        List<Breakpoint> bps = List.copyOf(state.breakpoints);
        List<Long> marks = List.copyOf(state.bookmarks);
        Long last = state.currentAddress.get();
        bg.submit("save session", () -> {
            List<SessionStore.SavedBreakpoint> saved = new ArrayList<>();
            for (Breakpoint bp : bps) {
                if (bp.address().isPresent()) {
                    long a = bp.address().getAsLong();
                    saved.add(new SessionStore.SavedBreakpoint(OptionalLong.of(a), b.resolve(a).source(), Optional.empty()));
                } else {
                    saved.add(new SessionStore.SavedBreakpoint(OptionalLong.empty(), Optional.empty(), bp.location()));
                }
            }
            SessionStore.Saved s = new SessionStore.Saved(b.path().toAbsolutePath(), SessionStore.sha256(b.path()),
                    saved, marks, last == null ? OptionalLong.empty() : OptionalLong.of(last));
            return store.save(s);
        }, path -> state.status.set("Session saved to " + path), e -> reportError("Cannot save the session", e));
    }

    /** Restores a saved session: opens its binary (asking to locate it if missing) and restores breakpoints. */
    public void loadSession(SessionStore store, Path file, SessionPrompts prompts) {
        bg.submit("read session", () -> store.load(file), saved -> {
            Path bin = saved.binary();
            if (!Files.isRegularFile(bin)) {
                Optional<Path> picked = prompts.locateBinary(bin);
                if (picked.isEmpty()) {
                    state.status.set("Session not loaded: the binary was not found");
                    return;
                }
                bin = picked.get();
            }
            Path target = bin;
            open(target, loaded -> bg.submit("hash", () -> SessionStore.sha256(target), hash -> {
                boolean same = hash.equals(saved.sha256());
                restore(saved, same);
                if (!same) {
                    prompts.warn("The binary has changed since this session was saved. "
                            + "Only breakpoints at source lines (file:line) were restored.");
                }
            }, e -> reportError("Cannot check the binary", e)));
        }, e -> reportError("Cannot load the session", e));
    }

    private void restore(SessionStore.Saved saved, boolean sameBinary) {
        int n = 0;
        for (SessionStore.SavedBreakpoint bp : saved.breakpoints()) {
            if (sameBinary && bp.address().isPresent()) {
                addBreakpoint(Breakpoint.at(bp.address().getAsLong()));
                n++;
            } else if (bp.source().isPresent()) {
                SourceLocation s = bp.source().get();
                addBreakpoint(Breakpoint.location(FrameRow.fileName(s.file()) + ":" + s.line()));
                n++;
            } else if (bp.location().isPresent()) {
                addBreakpoint(Breakpoint.location(bp.location().get()));
                n++;
            }
        }
        if (sameBinary) {
            state.bookmarks.setAll(saved.bookmarks());
            saved.lastAddress().ifPresent(this::goTo);
        }
        state.status.set("Session restored: " + n + " breakpoint(s)");
    }

    // ------------------------------------------------------------------ shutdown

    /** Closes the debugger (no GDB or program outlives the app) and stops background work. */
    public void shutdown() {
        try {
            closeDebugger();
        } finally {
            bg.shutdown();
            synchronized (inputLock) {
                deleteQuietly(stdinFile);
                stdinFile = null;
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    private void reportError(String title, Throwable e) {
        Throwable t = unwrap(e);
        boolean expected = t instanceof edu.mitwpu.bade.binary.InvalidBinaryException || t instanceof DebuggerException
                || t instanceof SessionStore.SessionFormatException || t instanceof IOException;
        if (expected) {
            LOG.info(title + ": " + message(t));
            LOG.log(Level.FINE, title, t);
        } else {
            LOG.log(Level.WARNING, title, t);
        }
        errors.error(title, message(t), t);
    }

    private static Throwable unwrap(Throwable e) {
        Throwable t = e;
        while ((t instanceof java.util.concurrent.ExecutionException || t instanceof java.util.concurrent.CompletionException)
                && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }

    static String message(Throwable e) {
        Throwable t = unwrap(e);
        String m = t.getMessage();
        return m == null || m.isBlank() ? t.getClass().getSimpleName() : m;
    }
}
