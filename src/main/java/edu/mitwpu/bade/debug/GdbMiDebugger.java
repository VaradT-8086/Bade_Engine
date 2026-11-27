package edu.mitwpu.bade.debug;

import edu.mitwpu.bade.arch.ArchBackend;
import edu.mitwpu.bade.arch.RegisterValue;
import edu.mitwpu.bade.arch.SourceLocation;
import edu.mitwpu.bade.arch.StackFrame;
import edu.mitwpu.bade.binary.ElfBinary;
import edu.mitwpu.bade.binary.ElfHeader;
import edu.mitwpu.bade.binary.ElfParser;
import edu.mitwpu.bade.binary.InvalidBinaryException;
import edu.mitwpu.bade.binary.LineResolver;
import edu.mitwpu.bade.binary.Symbol;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@link DebuggerAdapter} that drives GDB through its MI interpreter.
 *
 * <p>Threads: one reader each for GDB's stdout and stderr; one command thread, so commands are
 * serialized and each reply is matched by its token; one event thread that delivers
 * {@link DebugEvent}s, so listeners may call back into the debugger; one timer that batches
 * program output into at most 20 {@link DebugEvent.Output} events per second.
 *
 * <p>All addresses this class returns ({@code Stopped.pc}, frame addresses) are runtime
 * addresses. Converting them to static addresses is the controller's job.
 */
public final class GdbMiDebugger implements DebuggerAdapter, ProgramInput, StepOut {
    private static final Logger LOG = Logger.getLogger(GdbMiDebugger.class.getName());

    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);
    static final Duration FILE_TIMEOUT = Duration.ofSeconds(30);
    static final Duration INTERRUPT_GRACE = Duration.ofSeconds(2);
    static final int MAX_MEMORY_READ = 64 * 1024;
    static final int MAX_FRAMES = 10_000;
    static final long OUTPUT_FLUSH_MS = 50;              // at most 20 Output events per second
    static final int MAX_BATCH_CHARS = 4 * 1024 * 1024;

    public static final String GDB_NOT_FOUND = "GDB not found. Install it with: sudo apt install gdb";
    public static final String CANNOT_RUN = "This file cannot be run";
    public static final String PERMISSION_DENIED = "Permission denied: make the file executable (chmod +x)";
    public static final String PTRACE_BLOCKED = "The system does not allow debugging. "
            + "Check /proc/sys/kernel/yama/ptrace_scope or container permissions";
    public static final String GDB_DIED = "GDB exited unexpectedly";

    private static final Pattern MAPPING = Pattern.compile(
            "^\\s*(0x[0-9a-f]+)\\s+(0x[0-9a-f]+)\\s+(0x[0-9a-f]+)\\s+(0x[0-9a-f]+)\\s+(?:[rwxsp-]{4}\\s+)?(.*)$");
    private static final Pattern HEX = Pattern.compile("0x[0-9a-fA-F]+");

    private final ArchBackend backend;
    private final String gdbExecutable;
    private final List<Consumer<DebugEvent>> listeners = new CopyOnWriteArrayList<>();
    private final ExecutorService commands = Executors.newSingleThreadExecutor(daemon("gdb-commands"));
    private final ExecutorService events = Executors.newSingleThreadExecutor(daemon("gdb-events"));
    private final ScheduledExecutorService flusher =
            Executors.newSingleThreadScheduledExecutor(daemon("gdb-output"));
    private final AtomicLong nextToken = new AtomicLong(1);
    private final Map<Long, Pending> pending = new ConcurrentHashMap<>();
    private final Object stateLock = new Object();
    private final Object writeLock = new Object();
    private final Object closeLock = new Object();
    private final StringBuilder outputBuffer = new StringBuilder();
    private final Deque<String> recentStderr = new ArrayDeque<>();

    private volatile Process gdb;
    private volatile BufferedWriter gdbIn;
    private volatile DebugState state = DebugState.NOT_STARTED;
    private volatile boolean closed;
    private volatile Pending inFlight;
    private boolean outputTruncated;
    private Thread shutdownHook;

    // About the loaded file
    private volatile Path binary;
    private volatile boolean runnable = true;
    private volatile boolean pie = true;
    private volatile OptionalLong staticMain = OptionalLong.empty();
    private volatile List<String> arguments = List.of();
    /** Stdin for the next run; empty = /dev/null. */
    private volatile Optional<Path> stdin = Optional.empty();
    /** The -exec-arguments text GDB currently has. */
    private volatile String sentArguments;
    private List<String> registerNames;

    // About the current run
    private volatile long inferiorPid = -1;
    private volatile boolean interruptRequested;
    private volatile boolean exitReported;
    /** A Running event was emitted since the last stop or exit (GDB may send one *running per thread). */
    private volatile boolean runningReported;
    private volatile boolean needLoadBase;
    private volatile OptionalLong loadBase = OptionalLong.empty();
    private volatile boolean ptraceReported;
    private volatile boolean lastBacktraceTruncated;

    /** A command waiting for its reply. Console text is collected only when {@code capture}. */
    private record Pending(String command, CompletableFuture<MiRecord.Result> reply, StringBuilder console,
                           boolean capture) {}

    public GdbMiDebugger(ArchBackend backend) {
        this(backend, "gdb");
    }

    /** For tests: a different GDB executable (a wrapper, or a name that does not exist). */
    GdbMiDebugger(ArchBackend backend, String gdbExecutable) {
        this.backend = Objects.requireNonNull(backend);
        this.gdbExecutable = Objects.requireNonNull(gdbExecutable);
        flusher.scheduleAtFixedRate(this::flushOutput, OUTPUT_FLUSH_MS, OUTPUT_FLUSH_MS, TimeUnit.MILLISECONDS);
    }

    private static ThreadFactory daemon(String name) {
        return r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        };
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void start(Path binaryPath, List<String> args) throws DebuggerException {
        Objects.requireNonNull(binaryPath, "binary");
        List<String> arguments = args == null ? List.of() : List.copyOf(args);
        synchronized (this) {
            StateGuard.require(state, java.util.EnumSet.of(DebugState.NOT_STARTED), "start the debugger");
            Path file = binaryPath.toAbsolutePath().normalize();
            if (!Files.isRegularFile(file)) {
                throw new DebuggerException("Cannot debug " + file + ": file not found");
            }
            checkNoLineBreaks(file.toString(), "File names");
            for (String a : arguments) {
                checkNoLineBreaks(a, "Program arguments");
            }
            inspect(file);
            this.binary = file;
            this.arguments = arguments;
            try {
                launch("mi3");
                try {
                    setup(file, arguments);
                } catch (DebuggerException e) {
                    if (!mi3Rejected()) {
                        throw e;
                    }
                    LOG.info("GDB rejected MI3; retrying with MI2");
                    stopProcess();
                    launch("mi2");
                    setup(file, arguments);
                }
            } catch (DebuggerException e) {
                stopProcess();
                throw e;
            }
            setState(DebugState.READY);
        }
    }

    private static void checkNoLineBreaks(String s, String what) throws DebuggerException {
        if (s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0 || s.indexOf('\0') >= 0) {
            throw new DebuggerException(what + " cannot contain line breaks or NUL characters");
        }
    }

    /** Reads the ELF header to know whether the file can run and where main is. */
    private void inspect(Path file) {
        try {
            ElfBinary elf = new ElfParser(b -> LineResolver.NONE).load(file);
            ElfHeader h = elf.header();
            pie = h.type() == ElfHeader.ET_DYN;
            runnable = h.type() == ElfHeader.ET_EXEC
                    || (h.type() == ElfHeader.ET_DYN && (h.isPie() || h.entry() != 0));
            staticMain = elf.symbolByName("main").filter(s -> !s.isUndefined())
                    .map(Symbol::address).map(OptionalLong::of).orElse(OptionalLong.empty());
        } catch (InvalidBinaryException e) {
            LOG.log(Level.INFO, "Cannot inspect " + file + "; leaving the decision to GDB", e);
            runnable = true;
            pie = true;
            staticMain = OptionalLong.empty();
        }
    }

    private void launch(String interpreter) throws DebuggerException {
        ProcessBuilder pb = new ProcessBuilder(gdbExecutable, "--interpreter=" + interpreter,
                "--quiet", "--nx", "--nh");
        pb.environment().put("LC_MESSAGES", "C");   // GDB messages are matched in English
        pb.environment().remove("LANGUAGE");
        Process p;
        try {
            p = pb.start();
        } catch (IOException e) {
            throw new GdbNotFoundException(GDB_NOT_FOUND, e);
        }
        synchronized (recentStderr) {
            recentStderr.clear();
        }
        gdb = p;
        gdbIn = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
        startReader("gdb-stdout", p.getInputStream(), p, true);
        startReader("gdb-stderr", p.getErrorStream(), p, false);
        synchronized (closeLock) {
            if (shutdownHook == null) {
                shutdownHook = new Thread(this::close, "gdb-shutdown");
                Runtime.getRuntime().addShutdownHook(shutdownHook);
            }
        }
    }

    private boolean mi3Rejected() {
        synchronized (recentStderr) {
            return recentStderr.stream().anyMatch(l -> l.contains("mi3") && l.contains("nrecognized"));
        }
    }

    private void setup(Path file, List<String> args) throws DebuggerException {
        command("-gdb-set confirm off");
        command("-gdb-set pagination off");
        // Without async mode GDB does not read -exec-interrupt (or anything else) while the program runs.
        command("-gdb-set mi-async on");
        try {
            command("-gdb-set debuginfod enabled off");
        } catch (DebuggerException e) {
            LOG.fine("GDB has no debuginfod setting: " + e.getMessage());
        }
        command("-gdb-set disable-randomization on");
        command("-gdb-set startup-with-shell on");
        command("-file-exec-and-symbols " + miQuote(file.toString()), FILE_TIMEOUT);
        sendArguments();
        if (staticMain.isEmpty()) {
            try {
                staticMain = firstHex(command("-data-evaluate-expression &main").results().string("value"));
            } catch (DebuggerException e) {
                LOG.fine("No main symbol: " + e.getMessage());
            }
        }
    }

    /** {@code -exec-arguments} with the program arguments and the stdin redirection, if it changed. */
    private void sendArguments() throws DebuggerException {
        String text = execArguments(arguments, stdin);
        if (!text.equals(sentArguments)) {
            command("-exec-arguments " + text);
            sentArguments = text;
        }
    }

    /** The arguments followed by {@code < file} ({@code /dev/null} when there is no input file). */
    static String execArguments(List<String> args, Optional<Path> stdin) {
        String quoted = shellArguments(args);
        String in = stdin.map(p -> shellArguments(List.of(p.toString()))).orElse("/dev/null");
        return (quoted.isEmpty() ? "" : quoted + " ") + "< " + in;
    }

    @Override
    public void setStdin(Optional<Path> file) throws DebuggerException {
        Optional<Path> f = file == null ? Optional.empty() : file.map(p -> p.toAbsolutePath().normalize());
        if (f.isPresent()) {
            checkNoLineBreaks(f.get().toString(), "File names");
            if (!Files.isReadable(f.get())) {
                throw new DebuggerException("Cannot read the program input file " + f.get());
            }
        }
        stdin = f;
    }

    /** MI C-string quoting: wrap in double quotes, escape backslash and double quote. */
    static String miQuote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /**
     * {@code -exec-arguments} hands its raw text to {@code /bin/sh} (startup-with-shell), so each
     * argument is single-quoted for the shell; a {@code '} inside becomes {@code '\''}.
     */
    static String shellArguments(List<String> args) {
        StringBuilder sb = new StringBuilder();
        for (String a : args) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append('\'').append(a.replace("'", "'\\''")).append('\'');
        }
        return sb.toString();
    }

    @Override
    public void close() {
        synchronized (closeLock) {
            if (closed) {
                return;
            }
            closed = true;
        }
        stopProcess();
        setState(DebugState.DEAD);
        flushOutput();
        commands.shutdownNow();
        flusher.shutdownNow();
        events.shutdown();
        synchronized (closeLock) {
            if (shutdownHook != null && Thread.currentThread() != shutdownHook) {
                try {
                    Runtime.getRuntime().removeShutdownHook(shutdownHook);
                } catch (IllegalStateException e) {
                    // the JVM is already shutting down
                }
            }
        }
    }

    /** -gdb-exit, then destroy, then destroyForcibly; finally kill anything GDB started. */
    private void stopProcess() {
        Process p = gdb;
        if (p == null) {
            return;
        }
        List<ProcessHandle> children = p.descendants().toList();
        long pid = inferiorPid;
        try {
            if (p.isAlive()) {
                try {
                    write("-gdb-exit");
                } catch (IOException e) {
                    LOG.fine("GDB stdin closed: " + e.getMessage());
                }
                if (!p.waitFor(1, TimeUnit.SECONDS)) {
                    p.destroy();
                    if (!p.waitFor(1, TimeUnit.SECONDS)) {
                        p.destroyForcibly();
                        p.waitFor(1, TimeUnit.SECONDS);
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            p.destroyForcibly();
        }
        for (ProcessHandle child : children) {
            if (child.isAlive()) {
                child.destroyForcibly();
            }
        }
        if (pid > 0) {
            ProcessHandle.of(pid).filter(ProcessHandle::isAlive).ifPresent(ProcessHandle::destroyForcibly);
        }
        failPending(GDB_DIED);
        gdb = null;
    }

    // ------------------------------------------------------------------ commands

    @Override
    public int insertBreakpoint(String location) throws DebuggerException {
        StateGuard.require(state, StateGuard.BREAKPOINT_STATES, "set a breakpoint");
        if (location == null || location.isBlank()) {
            throw new DebuggerException("Breakpoint location is empty");
        }
        checkNoLineBreaks(location, "Breakpoint locations");
        String loc = location.trim();
        boolean quote = loc.chars().anyMatch(c -> Character.isWhitespace(c) || c == '"');
        MiRecord.Result r = command("-break-insert " + (quote ? miQuote(loc) : loc));
        String number = r.results().tuple("bkpt").flatMap(b -> b.string("number"))
                .orElseThrow(() -> new DebuggerException("GDB did not return a breakpoint number"));
        try {
            return Integer.parseInt(number.contains(".") ? number.substring(0, number.indexOf('.')) : number);
        } catch (NumberFormatException e) {
            throw new DebuggerException("GDB returned an invalid breakpoint number: " + number);
        }
    }

    @Override
    public void removeBreakpoint(int id) throws DebuggerException {
        StateGuard.require(state, StateGuard.BREAKPOINT_STATES, "remove a breakpoint");
        command("-break-delete " + id);
    }

    @Override
    public void run() throws DebuggerException {
        StateGuard.require(state, StateGuard.RUN_STATES, "run");
        if (!runnable) {
            throw new DebuggerException(CANNOT_RUN);
        }
        if (!Files.isExecutable(binary)) {
            throw new DebuggerException(PERMISSION_DENIED);
        }
        exitReported = false;
        runningReported = false;
        interruptRequested = false;
        needLoadBase = true;
        loadBase = OptionalLong.empty();
        inferiorPid = -1;
        sendArguments();
        command("-exec-run");
    }

    @Override
    public void cont() throws DebuggerException {
        StateGuard.require(state, StateGuard.STOPPED_ONLY, "continue");
        command("-exec-continue");
    }

    @Override
    public void stepOver() throws DebuggerException {
        StateGuard.require(state, StateGuard.STOPPED_ONLY, "step over");
        command("-exec-next");
    }

    @Override
    public void stepInto() throws DebuggerException {
        StateGuard.require(state, StateGuard.STOPPED_ONLY, "step into");
        command("-exec-step");
    }

    @Override
    public void stepInstruction() throws DebuggerException {
        StateGuard.require(state, StateGuard.STOPPED_ONLY, "step one instruction");
        command("-exec-step-instruction");
    }

    @Override
    public void stepOut() throws DebuggerException {
        StateGuard.require(state, StateGuard.STOPPED_ONLY, "step out");
        try {
            command("-exec-finish");
        } catch (DebuggerException e) {
            if (isOutermostFrameError(e.getMessage())) {
                throw new StepOut.OutermostFrameException();
            }
            throw e;
        }
    }

    /** GDB: {@code "finish" not meaningful in the outermost frame.} */
    static boolean isOutermostFrameError(String gdbMessage) {
        return gdbMessage != null && gdbMessage.toLowerCase(java.util.Locale.ROOT).contains("outermost frame");
    }

    @Override
    public void interrupt() throws DebuggerException {
        StateGuard.require(state, StateGuard.RUNNING_ONLY, "pause");
        interruptRequested = true;
        command("-exec-interrupt");
        if (!awaitNotRunning(INTERRUPT_GRACE)) {
            Process p = gdb;
            if (p != null && p.isAlive()) {
                LOG.info("No stop after -exec-interrupt; sending SIGINT to GDB");
                sendSigint(p.pid());
            }
        }
    }

    private boolean awaitNotRunning(Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        synchronized (stateLock) {
            while (state == DebugState.RUNNING) {
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    return false;
                }
                try {
                    TimeUnit.NANOSECONDS.timedWait(stateLock, left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return true;
    }

    private static void sendSigint(long pid) {
        try {
            Process k = new ProcessBuilder("kill", "-INT", Long.toString(pid))
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            k.waitFor(2, TimeUnit.SECONDS);
        } catch (IOException e) {
            LOG.log(Level.WARNING, "Could not send SIGINT to GDB", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void kill() throws DebuggerException {
        StateGuard.require(state, StateGuard.KILL_STATES, "stop the program");
        command("-interpreter-exec console \"kill\"");
        reportExit(OptionalInt.empty());
    }

    @Override
    public List<RegisterValue> readRegisters() throws DebuggerException {
        StateGuard.require(state, StateGuard.STOPPED_ONLY, "read registers");
        if (registerNames == null) {
            registerNames = command("-data-list-register-names").results().list("register-names")
                    .map(MiValue.MiList::strings).orElse(List.of());
        }
        Map<String, Integer> numberOf = new HashMap<>();
        for (int i = 0; i < registerNames.size(); i++) {
            numberOf.putIfAbsent(registerNames.get(i), i);
        }
        StringBuilder numbers = new StringBuilder();
        for (String name : backend.generalRegisters()) {
            Integer n = numberOf.get(name);
            if (n != null) {
                numbers.append(' ').append(n);
            }
        }
        if (numbers.length() == 0) {
            return List.of();
        }
        MiRecord.Result r = command("-data-list-register-values --skip-unavailable x" + numbers);
        Map<String, Long> values = new HashMap<>();
        for (MiValue.Tuple t : r.results().list("register-values").map(MiValue.MiList::tuples).orElse(List.of())) {
            Optional<String> num = t.string("number");
            Optional<String> value = t.string("value");
            if (num.isEmpty() || value.isEmpty()) {
                continue;
            }
            try {
                int n = Integer.parseInt(num.get());
                OptionalLong v = parseHex(value.get());
                if (n >= 0 && n < registerNames.size() && v.isPresent()) {
                    values.put(registerNames.get(n), v.getAsLong());
                }
            } catch (NumberFormatException e) {
                LOG.fine("Bad register entry " + t);
            }
        }
        List<RegisterValue> out = new ArrayList<>();
        for (String name : backend.generalRegisters()) {
            Long v = values.get(name);
            if (v != null) {
                out.add(new RegisterValue(name, v));
            }
        }
        return out;
    }

    @Override
    public byte[] readMemory(long runtimeAddress, int length) throws DebuggerException {
        StateGuard.require(state, StateGuard.STOPPED_ONLY, "read memory");
        if (length < 0) {
            throw new DebuggerException("Invalid memory length " + length);
        }
        if (length == 0) {
            return new byte[0];
        }
        int n = Math.min(length, MAX_MEMORY_READ);
        MiRecord.Result r;
        try {
            r = command("-data-read-memory-bytes 0x" + Long.toHexString(runtimeAddress) + " " + n);
        } catch (DebuggerException e) {
            throw new DebuggerException(String.format("Cannot read memory at 0x%x: %s", runtimeAddress,
                    e.getMessage()), e);
        }
        for (MiValue.Tuple block : r.results().list("memory").map(MiValue.MiList::tuples).orElse(List.of())) {
            OptionalLong begin = parseHex(block.string("begin").orElse(""));
            String hex = block.string("contents").orElse("");
            if (begin.isPresent() && begin.getAsLong() == runtimeAddress) {
                return decodeHex(hex, n);
            }
        }
        return new byte[0];
    }

    private static byte[] decodeHex(String hex, int max) throws DebuggerException {
        if (hex.length() % 2 != 0 || hex.length() / 2 > max) {
            throw new DebuggerException("GDB returned malformed memory contents");
        }
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(hex.charAt(2 * i), 16);
            int lo = Character.digit(hex.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new DebuggerException("GDB returned malformed memory contents");
            }
            out[i] = (byte) (hi << 4 | lo);
        }
        return out;
    }

    @Override
    public List<StackFrame> backtrace(int maxFrames) throws DebuggerException {
        StateGuard.require(state, StateGuard.STOPPED_ONLY, "read the call stack");
        if (maxFrames < 1) {
            return List.of();
        }
        int n = Math.min(maxFrames, MAX_FRAMES);
        int depth = n;
        try {
            depth = Integer.parseInt(command("-stack-info-depth " + (n + 1)).results().string("depth").orElse("0"));
        } catch (NumberFormatException e) {
            LOG.fine("Bad stack depth");
        }
        lastBacktraceTruncated = depth > n;
        MiRecord.Result r = command("-stack-list-frames 0 " + (n - 1));
        List<StackFrame> frames = new ArrayList<>();
        for (MiValue.Tuple f : r.results().list("stack").map(MiValue.MiList::tuples).orElse(List.of())) {
            int level;
            try {
                level = Integer.parseInt(f.string("level").orElse("-1"));
            } catch (NumberFormatException e) {
                continue;
            }
            long addr = parseHex(f.string("addr").orElse("")).orElse(0);
            frames.add(new StackFrame(level, addr, f.string("func").orElse("??"), source(f)));
        }
        return frames;
    }

    /** True if the last {@link #backtrace} returned fewer frames than the stack holds. */
    public boolean lastBacktraceTruncated() {
        return lastBacktraceTruncated;
    }

    /**
     * The file of the memory mapping that contains a runtime address (from {@code info proc
     * mappings}), for example a shared library path. Empty if unknown or not stopped.
     */
    public Optional<String> mappingAt(long runtimeAddress) {
        if (state != DebugState.STOPPED || isReaderThread()) {
            return Optional.empty();
        }
        try {
            String text = capture("-interpreter-exec console \"info proc mappings\"");
            for (String line : text.split("\n")) {
                Matcher m = MAPPING.matcher(line);
                if (!m.find()) {
                    continue;
                }
                long start = Long.parseUnsignedLong(m.group(1).substring(2), 16);
                long end = Long.parseUnsignedLong(m.group(2).substring(2), 16);
                if (Long.compareUnsigned(runtimeAddress, start) >= 0 && Long.compareUnsigned(runtimeAddress, end) < 0) {
                    String name = m.group(5).trim();
                    return Optional.of(name.isEmpty() ? "[anonymous mapping]" : name);
                }
            }
        } catch (DebuggerException | RuntimeException e) {
            LOG.log(Level.FINE, "Could not read the memory mappings", e);
        }
        return Optional.empty();
    }

    @Override
    public OptionalLong loadBase() {
        if (needLoadBase && state == DebugState.STOPPED && !isReaderThread()) {
            computeLoadBase();
        }
        return loadBase;
    }

    /**
     * After the first stop of a run: the lowest mapping of the binary from {@code info proc
     * mappings}; otherwise {@code &main} minus main's static address. Non-PIE files have base 0.
     */
    private synchronized void computeLoadBase() {
        if (!needLoadBase) {
            return;
        }
        if (!pie) {
            loadBase = OptionalLong.of(0);
            needLoadBase = false;
            return;
        }
        try {
            String real = binary.toRealPath().toString();
            String text = capture("-interpreter-exec console \"info proc mappings\"");
            OptionalLong lowest = OptionalLong.empty();
            for (String line : text.split("\n")) {
                Matcher m = MAPPING.matcher(line);
                if (m.find() && m.group(5).trim().equals(real)) {
                    long start = Long.parseUnsignedLong(m.group(1).substring(2), 16);
                    if (lowest.isEmpty() || Long.compareUnsigned(start, lowest.getAsLong()) < 0) {
                        lowest = OptionalLong.of(start);
                    }
                }
            }
            if (lowest.isEmpty() && staticMain.isPresent()) {
                OptionalLong runtimeMain = firstHex(command("-data-evaluate-expression &main").results().string("value"));
                if (runtimeMain.isPresent()) {
                    lowest = OptionalLong.of(runtimeMain.getAsLong() - staticMain.getAsLong());
                }
            }
            if (lowest.isPresent()) {
                loadBase = lowest;
                needLoadBase = false;
            }
        } catch (DebuggerException | IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "Could not determine the load base", e);
        }
    }

    @Override
    public DebugState state() {
        return state;
    }

    @Override
    public void addListener(Consumer<DebugEvent> listener) {
        listeners.add(Objects.requireNonNull(listener));
    }

    /** For tests. */
    OptionalLong gdbPid() {
        Process p = gdb;
        return p == null ? OptionalLong.empty() : OptionalLong.of(p.pid());
    }

    /** For tests. */
    OptionalLong inferiorPid() {
        return inferiorPid > 0 ? OptionalLong.of(inferiorPid) : OptionalLong.empty();
    }

    // ------------------------------------------------------------------ MI transport

    private MiRecord.Result command(String command) throws DebuggerException {
        return command(command, DEFAULT_TIMEOUT);
    }

    private MiRecord.Result command(String command, Duration timeout) throws DebuggerException {
        return submit(command, timeout, false).result;
    }

    /** Runs a console command and returns the console text it printed (not shown as Output). */
    private String capture(String command) throws DebuggerException {
        return submit(command, DEFAULT_TIMEOUT, true).console;
    }

    private record Reply(MiRecord.Result result, String console) {}

    private Reply submit(String command, Duration timeout, boolean capture) throws DebuggerException {
        if (isReaderThread()) {
            throw new IllegalStateException("GDB commands cannot be sent from the reader thread");
        }
        Future<Reply> f;
        try {
            f = commands.submit(() -> send(command, timeout, capture));
        } catch (RejectedExecutionException e) {
            throw new DebuggerException("The debugger is closed");
        }
        try {
            return f.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            f.cancel(true);
            throw new DebuggerException("Interrupted while waiting for GDB");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof DebuggerException de) {
                throw de;
            }
            throw new DebuggerException("GDB command failed: " + command, e.getCause());
        }
    }

    /** Runs on the command thread: one command in flight at a time. */
    private Reply send(String command, Duration timeout, boolean capture) throws DebuggerException {
        Process p = gdb;
        if (p == null || !p.isAlive()) {
            throw new DebuggerException(GDB_DIED);
        }
        long token = nextToken.getAndIncrement();
        Pending pend = new Pending(command, new CompletableFuture<>(), new StringBuilder(), capture);
        pending.put(token, pend);
        inFlight = pend;
        try {
            write(token + command);
            MiRecord.Result r = pend.reply().get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (r.resultClass().equals("error")) {
                String msg = r.results().string("msg").orElse("GDB reported an error");
                throw new DebuggerException(friendly(msg));
            }
            String console;
            synchronized (pend.console()) {
                console = pend.console().toString();
            }
            return new Reply(r, console);
        } catch (TimeoutException e) {
            String msg = "GDB did not respond to " + command;
            emit(new DebugEvent.Error(msg, false));
            throw new DebuggerException(msg);
        } catch (IOException e) {
            throw new DebuggerException(GDB_DIED, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DebuggerException("Interrupted while waiting for GDB");
        } catch (ExecutionException e) {
            Throwable c = e.getCause();
            throw c instanceof DebuggerException de ? de : new DebuggerException(GDB_DIED, c);
        } finally {
            pending.remove(token);
            inFlight = null;
        }
    }

    private void write(String line) throws IOException {
        BufferedWriter w = gdbIn;
        if (w == null) {
            throw new IOException("GDB is not running");
        }
        synchronized (writeLock) {
            w.write(line);
            w.write('\n');
            w.flush();
        }
    }

    /** Turns GDB messages into the user-facing messages of BUILD_WORKFLOW 5.5. */
    static String friendly(String gdbMessage) {
        String lower = gdbMessage.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("ptrace") && lower.contains("not permitted")) {
            return PTRACE_BLOCKED;
        }
        if (lower.contains("exited with code 126")) {
            return PERMISSION_DENIED;
        }
        return gdbMessage;
    }

    private void failPending(String message) {
        for (Pending p : pending.values()) {
            p.reply().completeExceptionally(new DebuggerException(message));
        }
    }

    // ------------------------------------------------------------------ reader threads

    private void startReader(String name, InputStream in, Process owner, boolean stdout) {
        Thread t = new Thread(() -> readLoop(in, owner, stdout), name);
        t.setDaemon(true);
        t.start();
    }

    private boolean isReaderThread() {
        String n = Thread.currentThread().getName();
        return n.equals("gdb-stdout") || n.equals("gdb-stderr");
    }

    private void readLoop(InputStream in, Process owner, boolean stdout) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                try {
                    if (stdout) {
                        handleLine(line);
                    } else {
                        handleStderr(line);
                    }
                } catch (RuntimeException e) {
                    LOG.log(Level.WARNING, "Error handling GDB output line", e);
                }
            }
        } catch (IOException e) {
            LOG.log(Level.FINE, "GDB stream closed", e);
        }
        if (stdout) {
            onGdbExit(owner);
        }
    }

    private void onGdbExit(Process owner) {
        if (owner != gdb && gdb != null) {
            return;   // an earlier process (e.g. the MI3 attempt) ended
        }
        failPending(GDB_DIED);
        if (!closed && state != DebugState.NOT_STARTED) {
            setState(DebugState.DEAD);
            emit(new DebugEvent.Error(GDB_DIED, true));
        }
    }

    private void handleStderr(String line) {
        synchronized (recentStderr) {
            recentStderr.addLast(line);
            while (recentStderr.size() > 20) {
                recentStderr.removeFirst();
            }
        }
        checkPtrace(line);
        output(line + "\n");   // the program's stderr arrives here too
    }

    void handleLine(String line) {
        Optional<MiRecord> rec = MiParser.parse(line);
        if (rec.isEmpty()) {
            OptionalInt at = MiParser.embeddedRecordStart(line);
            if (at.isPresent()) {
                output(line.substring(0, at.getAsInt()));
                rec = MiParser.parse(line.substring(at.getAsInt()));
            }
        }
        if (rec.isEmpty()) {
            output(line + "\n");   // the program shares GDB's stdout
            return;
        }
        MiRecord r = rec.get();
        if (r instanceof MiRecord.Prompt) {
            return;
        }
        if (r instanceof MiRecord.Stream s) {
            onStream(s);
        } else if (r instanceof MiRecord.Result res) {
            onResult(res);
        } else if (r instanceof MiRecord.Async a) {
            onAsync(a);
        }
    }

    private void onStream(MiRecord.Stream s) {
        checkPtrace(s.text());
        switch (s.kind()) {
            case '~' -> {
                Pending p = inFlight;
                if (p != null && p.capture()) {
                    synchronized (p.console()) {
                        p.console().append(s.text());
                    }
                } else {
                    output(s.text());
                }
            }
            case '@' -> output(s.text());
            default -> LOG.fine("gdb log: " + s.text().trim());
        }
    }

    private void checkPtrace(String text) {
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("ptrace") && lower.contains("not permitted") && !ptraceReported) {
            ptraceReported = true;
            emit(new DebugEvent.Error(PTRACE_BLOCKED, false));
        }
    }

    private void onResult(MiRecord.Result r) {
        if (r.resultClass().equals("running")) {
            setState(DebugState.RUNNING);
        }
        if (r.token().isPresent()) {
            Pending p = pending.get(r.token().getAsLong());
            if (p != null) {
                p.reply().complete(r);
            } else {
                LOG.fine("Reply for unknown token " + r.token().getAsLong());
            }
        }
    }

    private void onAsync(MiRecord.Async a) {
        switch (a.asyncClass()) {
            case "running" -> onRunning();
            case "stopped" -> onStopped(a.results());
            case "thread-group-started" -> a.results().string("pid").ifPresent(p -> {
                try {
                    inferiorPid = Long.parseLong(p);
                } catch (NumberFormatException e) {
                    LOG.fine("Bad pid " + p);
                }
            });
            default -> { }
        }
    }

    /** {@code *running}: one {@link DebugEvent.Running} per resume, however many threads GDB reports. */
    private void onRunning() {
        setState(DebugState.RUNNING);
        if (!runningReported) {
            runningReported = true;
            emit(new DebugEvent.Running());
        }
    }

    private void onStopped(MiValue.Tuple t) {
        String reason = t.string("reason").orElse("");
        Optional<String> signal = t.string("signal-name");
        switch (reason) {
            case "exited-normally" -> reportExit(OptionalInt.of(0));
            case "exited" -> reportExit(parseExitCode(t.string("exit-code").orElse("")));
            case "exited-signalled" -> {
                signal.ifPresent(s -> output("Program terminated with signal " + s + ".\n"));
                reportExit(OptionalInt.empty());
            }
            default -> {
                MiValue.Tuple frame = t.tuple("frame").orElse(MiValue.Tuple.EMPTY);
                long pc = parseHex(frame.string("addr").orElse("")).orElse(0);
                StopReason why = stopReason(reason, signal);
                interruptRequested = false;
                runningReported = false;
                setState(DebugState.STOPPED);
                DebugEvent.Stopped ev = new DebugEvent.Stopped(why, pc, signal, source(frame));
                emit(ev, true);
            }
        }
    }

    private StopReason stopReason(String reason, Optional<String> signal) {
        if (interruptRequested && (reason.isEmpty()
                || (reason.equals("signal-received") && signal.map(s -> s.equals("SIGINT") || s.equals("0")).orElse(true)))) {
            return StopReason.INTERRUPTED;
        }
        return switch (reason) {
            case "breakpoint-hit", "watchpoint-trigger", "read-watchpoint-trigger",
                 "access-watchpoint-trigger" -> StopReason.BREAKPOINT;
            case "end-stepping-range", "function-finished", "location-reached" -> StopReason.STEP;
            case "signal-received" -> StopReason.SIGNAL;
            default -> StopReason.OTHER;
        };
    }

    private void reportExit(OptionalInt code) {
        synchronized (stateLock) {
            if (exitReported) {
                return;
            }
            exitReported = true;
        }
        interruptRequested = false;
        runningReported = false;
        setState(DebugState.EXITED);
        emit(new DebugEvent.Exited(code));
    }

    /** GDB prints exit codes in octal ("02", "0377"). */
    static OptionalInt parseExitCode(String s) {
        if (s.isEmpty()) {
            return OptionalInt.empty();
        }
        try {
            return OptionalInt.of(Integer.parseInt(s, 8));
        } catch (NumberFormatException e) {
            try {
                return OptionalInt.of(Integer.parseInt(s));
            } catch (NumberFormatException e2) {
                return OptionalInt.empty();
            }
        }
    }

    private static Optional<SourceLocation> source(MiValue.Tuple frame) {
        Optional<String> file = frame.string("fullname").or(() -> frame.string("file"));
        Optional<String> line = frame.string("line");
        if (file.isEmpty() || line.isEmpty()) {
            return Optional.empty();
        }
        try {
            int n = Integer.parseInt(line.get());
            return n > 0 ? Optional.of(new SourceLocation(file.get(), n)) : Optional.empty();
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    static OptionalLong parseHex(String s) {
        String t = s.trim();
        if (!t.startsWith("0x") || t.length() < 3 || t.length() > 18) {
            return OptionalLong.empty();
        }
        try {
            return OptionalLong.of(Long.parseUnsignedLong(t.substring(2), 16));
        } catch (NumberFormatException e) {
            return OptionalLong.empty();
        }
    }

    private static OptionalLong firstHex(Optional<String> s) {
        if (s.isEmpty()) {
            return OptionalLong.empty();
        }
        Matcher m = HEX.matcher(s.get());
        return m.find() ? parseHex(m.group().toLowerCase(java.util.Locale.ROOT)) : OptionalLong.empty();
    }

    // ------------------------------------------------------------------ state and events

    private void setState(DebugState s) {
        synchronized (stateLock) {
            if (state == DebugState.DEAD && s != DebugState.DEAD) {
                return;
            }
            state = s;
            stateLock.notifyAll();
        }
    }

    private void output(String text) {
        if (text.isEmpty()) {
            return;
        }
        synchronized (outputBuffer) {
            if (outputBuffer.length() + text.length() <= MAX_BATCH_CHARS) {
                outputBuffer.append(text);
            } else if (!outputTruncated) {
                outputTruncated = true;
                outputBuffer.append("\n[... output truncated ...]\n");
            }
        }
    }

    /** Sends buffered program output as one Output event. Runs every 50 ms. */
    private void flushOutput() {
        synchronized (outputBuffer) {
            flushOutputLocked();
        }
    }

    private void flushOutputLocked() {
        if (outputBuffer.length() == 0) {
            return;
        }
        String text = outputBuffer.toString();
        outputBuffer.setLength(0);
        outputTruncated = false;
        dispatch(() -> deliver(new DebugEvent.Output(text)));
    }

    private void emit(DebugEvent event) {
        emit(event, false);
    }

    /** Queues an event after any buffered output, so listeners see output and events in order. */
    private void emit(DebugEvent event, boolean firstResolveLoadBase) {
        synchronized (outputBuffer) {
            flushOutputLocked();
            dispatch(() -> {
                if (firstResolveLoadBase && needLoadBase && state == DebugState.STOPPED) {
                    computeLoadBase();
                }
                deliver(event);
            });
        }
    }

    private void dispatch(Runnable r) {
        try {
            events.execute(r);
        } catch (RejectedExecutionException e) {
            LOG.fine("Event dropped after close");
        }
    }

    private void deliver(DebugEvent event) {
        for (Consumer<DebugEvent> l : listeners) {
            try {
                l.accept(event);
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Debug event listener failed", e);
            }
        }
    }
}
