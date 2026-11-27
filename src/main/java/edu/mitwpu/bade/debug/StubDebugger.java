package edu.mitwpu.bade.debug;

import edu.mitwpu.bade.arch.ArchBackend;
import edu.mitwpu.bade.arch.RegisterValue;
import edu.mitwpu.bade.arch.SourceLocation;
import edu.mitwpu.bade.arch.StackFrame;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * In-memory debugger with fixed data, for building the UI without GDB.
 * Follows the same state rules as the real adapter. Events are delivered synchronously.
 */
public final class StubDebugger implements DebuggerAdapter, ProgramInput, StepOut {
    private static final Logger LOG = Logger.getLogger(StubDebugger.class.getName());
    public static final long STUB_LOAD_BASE = 0x555555554000L;
    private static final long STUB_PC = STUB_LOAD_BASE + 0x1139;
    private static final int MAX_MEMORY_READ = 64 * 1024;

    private final ArchBackend backend;
    private final List<Consumer<DebugEvent>> listeners = new CopyOnWriteArrayList<>();
    private volatile DebugState state = DebugState.NOT_STARTED;
    private int nextBreakpoint = 1;
    private final List<Integer> breakpoints = new ArrayList<>();
    private static final long STUB_CALLER_PC = STUB_LOAD_BASE + 0x1160;
    private long pc = STUB_PC;
    /** True after a Step Out from {@code helper}: frame 0 is then {@code main}, the outermost frame. */
    private boolean inCaller;
    private volatile Optional<Path> stdin = Optional.empty();

    public StubDebugger(ArchBackend backend) {
        this.backend = backend;
    }

    @Override
    public synchronized void start(Path binary, List<String> args) throws DebuggerException {
        require("start", EnumSet.of(DebugState.NOT_STARTED));
        state = DebugState.READY;
    }

    @Override
    public void setStdin(Optional<Path> file) {
        stdin = file == null ? Optional.empty() : file;
    }

    /** The stdin file given by {@link #setStdin}, for tests. */
    public Optional<Path> stdin() {
        return stdin;
    }

    @Override
    public synchronized int insertBreakpoint(String location) throws DebuggerException {
        require("set a breakpoint", EnumSet.of(DebugState.READY, DebugState.STOPPED, DebugState.EXITED));
        if (location == null || location.isBlank()) {
            throw new DebuggerException("Breakpoint location is empty");
        }
        int id = nextBreakpoint++;
        breakpoints.add(id);
        return id;
    }

    @Override
    public synchronized void removeBreakpoint(int id) throws DebuggerException {
        require("remove a breakpoint", EnumSet.of(DebugState.READY, DebugState.STOPPED, DebugState.EXITED));
        if (!breakpoints.remove(Integer.valueOf(id))) {
            throw new DebuggerException("No breakpoint number " + id + ".");
        }
    }

    @Override
    public void run() throws DebuggerException {
        synchronized (this) {
            require("run", EnumSet.of(DebugState.READY, DebugState.EXITED));
            pc = STUB_PC;
            inCaller = false;
        }
        fire(new DebugEvent.Running());
        stopAt(breakpoints.isEmpty() ? StopReason.OTHER : StopReason.BREAKPOINT);
    }

    @Override public void cont() throws DebuggerException { resume("continue"); exit(); }
    @Override public void stepOver() throws DebuggerException { resume("step"); pc += 4; stopAt(StopReason.STEP); }
    @Override public void stepInto() throws DebuggerException { resume("step"); pc += 4; stopAt(StopReason.STEP); }
    @Override public void stepInstruction() throws DebuggerException { resume("step"); pc += 1; stopAt(StopReason.STEP); }

    /** From {@code helper}: stops in {@code main}. From {@code main}: refused, like GDB in the outermost frame. */
    @Override
    public void stepOut() throws DebuggerException {
        synchronized (this) {
            require("step out", EnumSet.of(DebugState.STOPPED));
            if (inCaller) {
                throw new StepOut.OutermostFrameException();
            }
        }
        fire(new DebugEvent.Running());
        synchronized (this) {
            inCaller = true;
            pc = STUB_CALLER_PC;
        }
        stopAt(StopReason.STEP);
    }

    @Override
    public void interrupt() throws DebuggerException {
        synchronized (this) {
            require("pause", EnumSet.of(DebugState.RUNNING));
        }
        stopAt(StopReason.INTERRUPTED);
    }

    @Override
    public void kill() throws DebuggerException {
        synchronized (this) {
            require("stop", EnumSet.of(DebugState.RUNNING, DebugState.STOPPED));
        }
        exit();
    }

    @Override
    public synchronized List<RegisterValue> readRegisters() throws DebuggerException {
        require("read registers", EnumSet.of(DebugState.STOPPED));
        List<RegisterValue> out = new ArrayList<>();
        long v = 0x1000;
        for (String name : backend.generalRegisters()) {
            long value = name.equals(backend.pcRegister()) ? pc
                    : name.equals(backend.spRegister()) ? 0x7fffffffe000L : v;
            out.add(new RegisterValue(name, value));
            v += 0x10;
        }
        return out;
    }

    @Override
    public synchronized byte[] readMemory(long runtimeAddress, int length) throws DebuggerException {
        require("read memory", EnumSet.of(DebugState.STOPPED));
        if (length < 0) {
            throw new DebuggerException("Invalid memory length " + length);
        }
        return new byte[Math.min(length, MAX_MEMORY_READ)];
    }

    @Override
    public synchronized List<StackFrame> backtrace(int maxFrames) throws DebuggerException {
        require("read the call stack", EnumSet.of(DebugState.STOPPED));
        List<StackFrame> all = inCaller
                ? List.of(
                        new StackFrame(0, pc, "main", Optional.of(new SourceLocation("hello.c", 11))),
                        new StackFrame(1, 0x7ffff7c29d90L, "__libc_start_call_main", Optional.empty()))
                : List.of(
                        new StackFrame(0, pc, "helper", Optional.of(new SourceLocation("hello.c", 5))),
                        new StackFrame(1, STUB_CALLER_PC, "main", Optional.of(new SourceLocation("hello.c", 11))),
                        new StackFrame(2, 0x7ffff7c29d90L, "__libc_start_call_main", Optional.empty()));
        return all.subList(0, Math.max(0, Math.min(maxFrames, all.size())));
    }

    @Override
    public synchronized OptionalLong loadBase() {
        return state == DebugState.STOPPED ? OptionalLong.of(STUB_LOAD_BASE) : OptionalLong.empty();
    }

    @Override public DebugState state() { return state; }

    @Override
    public void addListener(Consumer<DebugEvent> listener) {
        listeners.add(listener);
    }

    @Override
    public synchronized void close() {
        state = DebugState.DEAD;
    }

    private void resume(String action) throws DebuggerException {
        synchronized (this) {
            require(action, EnumSet.of(DebugState.STOPPED));
        }
        fire(new DebugEvent.Running());
    }

    private void stopAt(StopReason reason) {
        int line;
        synchronized (this) {
            state = DebugState.STOPPED;
            line = inCaller ? 11 : 5;
        }
        fire(new DebugEvent.Stopped(reason, pc, Optional.empty(),
                Optional.of(new SourceLocation("hello.c", line))));
    }

    private void exit() {
        synchronized (this) {
            state = DebugState.EXITED;
        }
        fire(new DebugEvent.Output("Hello from the stub debugger\n"));
        fire(new DebugEvent.Exited(OptionalInt.of(0)));
    }

    private void fire(DebugEvent event) {
        if (event instanceof DebugEvent.Running) {
            synchronized (this) {
                state = DebugState.RUNNING;
            }
        }
        for (Consumer<DebugEvent> l : listeners) {
            try {
                l.accept(event);
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Debug event listener failed", e);
            }
        }
    }

    private void require(String action, EnumSet<DebugState> allowed) throws DebuggerException {
        StateGuard.require(state, allowed, action);
    }
}
