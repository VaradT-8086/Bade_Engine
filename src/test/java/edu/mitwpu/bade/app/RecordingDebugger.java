package edu.mitwpu.bade.app;

import edu.mitwpu.bade.arch.ArchBackend;
import edu.mitwpu.bade.arch.RegisterValue;
import edu.mitwpu.bade.arch.StackFrame;
import edu.mitwpu.bade.debug.DebugEvent;
import edu.mitwpu.bade.debug.DebugState;
import edu.mitwpu.bade.debug.DebuggerAdapter;
import edu.mitwpu.bade.debug.DebuggerException;
import edu.mitwpu.bade.debug.ProgramInput;
import edu.mitwpu.bade.debug.StepOut;
import edu.mitwpu.bade.debug.StubDebugger;

import java.nio.file.Path;
import java.nio.file.Files;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** {@link StubDebugger} that records every call, and can inject events. */
final class RecordingDebugger implements DebuggerAdapter, ProgramInput, StepOut {
    final StubDebugger stub;
    final List<String> calls = new CopyOnWriteArrayList<>();
    private final List<Consumer<DebugEvent>> listeners = new CopyOnWriteArrayList<>();
    /** If set, returned by {@link #loadBase()} instead of the stub's value. */
    volatile OptionalLong loadBaseOverride;

    RecordingDebugger(ArchBackend backend) {
        stub = new StubDebugger(backend);
    }

    void inject(DebugEvent e) {
        for (Consumer<DebugEvent> l : listeners) {
            l.accept(e);
        }
    }

    boolean called(String prefix) {
        return calls.stream().anyMatch(c -> c.startsWith(prefix));
    }

    @Override public void start(Path binary, List<String> args) throws DebuggerException { calls.add("start " + args); stub.start(binary, args); }
    @Override public int insertBreakpoint(String location) throws DebuggerException { calls.add("break " + location); return stub.insertBreakpoint(location); }
    @Override public void removeBreakpoint(int id) throws DebuggerException { calls.add("delete " + id); stub.removeBreakpoint(id); }
    @Override public void run() throws DebuggerException { calls.add("run"); stub.run(); }
    @Override public void cont() throws DebuggerException { calls.add("cont"); stub.cont(); }
    @Override public void stepOver() throws DebuggerException { calls.add("next"); stub.stepOver(); }
    @Override public void stepInto() throws DebuggerException { calls.add("step"); stub.stepInto(); }
    @Override public void stepInstruction() throws DebuggerException { calls.add("stepi"); stub.stepInstruction(); }
    @Override public void stepOut() throws DebuggerException { calls.add("finish"); stub.stepOut(); }
    @Override public void interrupt() throws DebuggerException { calls.add("interrupt"); stub.interrupt(); }
    @Override public void kill() throws DebuggerException { calls.add("kill"); stub.kill(); }
    @Override public List<RegisterValue> readRegisters() throws DebuggerException { return stub.readRegisters(); }
    @Override public byte[] readMemory(long a, int n) throws DebuggerException { return stub.readMemory(a, n); }
    @Override public List<StackFrame> backtrace(int max) throws DebuggerException { return stub.backtrace(max); }
    @Override public OptionalLong loadBase() { OptionalLong o = loadBaseOverride; return o != null ? o : stub.loadBase(); }
    @Override public DebugState state() { return stub.state(); }

    @Override
    public void addListener(Consumer<DebugEvent> listener) {
        listeners.add(listener);
        stub.addListener(listener);
    }

    /** Contents of the stdin file at each run (read immediately, since the controller may delete it later); "" = /dev/null. */
    final List<String> stdinContents = new CopyOnWriteArrayList<>();

    @Override
    public void setStdin(Optional<Path> file) throws DebuggerException {
        calls.add("stdin " + file.isPresent());
        try {
            stdinContents.add(file.isPresent() ? Files.readString(file.get()) : "");
        } catch (IOException e) {
            throw new DebuggerException("cannot read " + file.get());
        }
        stub.setStdin(file);
    }

    @Override public void close() { calls.add("close"); stub.close(); }
}
