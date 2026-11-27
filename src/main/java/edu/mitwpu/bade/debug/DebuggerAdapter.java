package edu.mitwpu.bade.debug;

import edu.mitwpu.bade.arch.RegisterValue;
import edu.mitwpu.bade.arch.StackFrame;

import java.nio.file.Path;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.Consumer;

public interface DebuggerAdapter extends AutoCloseable {
    void start(Path binary, List<String> args) throws DebuggerException;
    int  insertBreakpoint(String location) throws DebuggerException;
    void removeBreakpoint(int id) throws DebuggerException;
    void run() throws DebuggerException;
    void cont() throws DebuggerException;
    void stepOver() throws DebuggerException;
    void stepInto() throws DebuggerException;
    void stepInstruction() throws DebuggerException;
    void interrupt() throws DebuggerException;
    void kill() throws DebuggerException;
    List<RegisterValue> readRegisters() throws DebuggerException;
    byte[] readMemory(long runtimeAddress, int length) throws DebuggerException;
    List<StackFrame> backtrace(int maxFrames) throws DebuggerException;
    OptionalLong loadBase();
    DebugState state();               // NOT_STARTED, READY, RUNNING, STOPPED, EXITED, DEAD
    void addListener(Consumer<DebugEvent> listener);
    @Override void close();           // always safe to call, even twice
}
