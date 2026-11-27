package edu.mitwpu.bade.app;

import edu.mitwpu.bade.arch.SourceLocation;
import edu.mitwpu.bade.binary.ElfBinary;
import edu.mitwpu.bade.binary.ElfHeader;
import edu.mitwpu.bade.binary.InvalidBinaryException;
import edu.mitwpu.bade.debug.DebugEvent;
import edu.mitwpu.bade.debug.StopReason;
import edu.mitwpu.bade.debug.StepOut;
import edu.mitwpu.bade.debug.StubDebugger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * AppController with StubDebugger and a fake ElfBinary. Background work and UI updates run
 * synchronously on the test thread, so every action has finished when the call returns.
 */
class AppControllerTest {
    static final long BASE = StubDebugger.STUB_LOAD_BASE;

    /** Runs jobs inline. */
    static final class SyncBackground implements Background {
        @Override
        public <T> void submit(String name, Callable<T> work, Consumer<? super T> ok, Consumer<Throwable> fail) {
            T v;
            try {
                v = work.call();
            } catch (Throwable t) {
                fail.accept(t);
                return;
            }
            ok.accept(v);
        }

        @Override public void shutdown() { }
    }

    /** Queues jobs until {@link #runAll} is called, to observe the state while work is in flight. */
    static final class DeferredBackground implements Background {
        final java.util.ArrayDeque<Runnable> jobs = new java.util.ArrayDeque<>();

        @Override
        public <T> void submit(String name, Callable<T> work, Consumer<? super T> ok, Consumer<Throwable> fail) {
            jobs.add(() -> new SyncBackground().submit(name, work, ok, fail));
        }

        void runAll() {
            while (!jobs.isEmpty()) {
                jobs.poll().run();
            }
        }

        @Override public void shutdown() { }
    }

    record Shown(String title, String message) {}

    AppState state;
    AppController c;
    List<RecordingDebugger> debuggers;
    List<Shown> errors;
    ElfBinary binary;
    Optional<String> gdbProblem;

    @BeforeEach
    void setUp() {
        state = new AppState();
        debuggers = new ArrayList<>();
        errors = new ArrayList<>();
        binary = FakeElfBinary.pie();
        gdbProblem = Optional.empty();
        Modules modules = new Modules(
                p -> {
                    if (p.toString().endsWith("bad")) {
                        throw new InvalidBinaryException("Not an ELF file");
                    }
                    return binary;
                },
                Modules.stubs().arch(),
                be -> {
                    RecordingDebugger d = new RecordingDebugger(be);
                    debuggers.add(d);
                    return d;
                },
                () -> gdbProblem, "test");
        this.modules = modules;
        c = new AppController(state, modules, Runnable::run, new SyncBackground(),
                (t, m, e) -> errors.add(new Shown(t, m)));
        c.checkDebugger();
    }

    Modules modules;

    /** Replaces the controller with one whose background jobs wait for {@link DeferredBackground#runAll}. */
    DeferredBackground deferred() {
        DeferredBackground bg = new DeferredBackground();
        c = new AppController(state, modules, Runnable::run, bg, (t, m, e) -> errors.add(new Shown(t, m)));
        c.checkDebugger();
        bg.runAll();
        return bg;
    }

    RecordingDebugger dbg() {
        return debuggers.get(debuggers.size() - 1);
    }

    void open() {
        c.open(Path.of("/tmp/fake"));
    }

    // ------------------------------------------------------------------ opening

    @Test
    void openShowsTheFileAndGoesToMain() {
        open();
        assertSame(binary, state.binary.get());
        assertEquals(SessionState.IDLE, state.session.get());
        assertEquals(FakeElfBinary.MAIN, state.currentAddress.get());
        assertEquals("main", state.currentResolved.get().function());
        assertNull(state.notRunnableReason.get());
        assertFalse(state.loading.get());
        assertTrue(debuggers.isEmpty(), "the debugger starts only on Run");
    }

    @Test
    void openFailureKeepsThePreviousFile() {
        open();
        c.open(Path.of("/tmp/bad"));
        assertSame(binary, state.binary.get());
        assertEquals(1, errors.size());
        assertEquals("Not an ELF file", errors.get(0).message());
        assertEquals(SessionState.IDLE, state.session.get());
        assertFalse(state.loading.get());
    }

    @Test
    void openWhileDebuggingClosesTheDebugger() {
        open();
        c.runOrRestart();
        RecordingDebugger first = dbg();
        open();
        assertTrue(first.called("close"));
        assertEquals(SessionState.IDLE, state.session.get());
        assertNull(state.pc.get());
        assertTrue(state.registers.isEmpty());
    }

    // ------------------------------------------------------------------ stops and PIE conversion

    @Test
    void stopConvertsRuntimeAddressesToStatic() {
        open();
        c.runOrRestart();
        assertEquals(SessionState.STOPPED, state.session.get());
        assertEquals(BASE, state.loadBase.get());
        assertEquals(FakeElfBinary.HELPER, state.pc.get(), "PC 0x5555...139 minus the load base");
        assertEquals(FakeElfBinary.HELPER, state.currentAddress.get());
        assertEquals(18, state.registers.size());
        assertEquals(3, state.frames.size());
        FrameRow main = state.frames.get(1);
        assertEquals(FakeElfBinary.MAIN, main.staticAddress());
        assertTrue(main.insideBinary());
        assertFalse(state.frames.get(2).insideBinary(), "libc frame is outside the file");
        assertEquals(Optional.of(new SourceLocation("hello.c", 5)), state.currentResolved.get().source(),
                "source from the debugger wins");
        assertEquals(1, state.stopCount.get());
    }

    @Test
    void nonPieUsesStaticAddressesUnchanged() {
        binary = new FakeElfBinary(Path.of("/tmp/fake-exec"), ElfHeader.ET_EXEC, false);
        open();
        c.toggleBreakpoint(FakeElfBinary.HELPER);
        c.runOrRestart();
        assertTrue(dbg().calls.contains("break *0x1139"), dbg().calls.toString());
        assertEquals(0L, state.loadBase.get());
        assertEquals(BASE + 0x1139, state.pc.get(), "base 0: static == runtime");
    }

    @Test
    void stepMovesThePcAndMarksChangedRegisters() {
        open();
        c.runOrRestart();
        assertTrue(state.registers.stream().noneMatch(RegisterRow::changed), "first stop has nothing to compare");
        c.stepInstruction();
        assertEquals(SessionState.STOPPED, state.session.get());
        assertEquals(FakeElfBinary.HELPER + 1, state.pc.get());
        RegisterRow rip = state.registers.stream().filter(r -> r.name().equals("rip")).findFirst().orElseThrow();
        RegisterRow rax = state.registers.stream().filter(r -> r.name().equals("rax")).findFirst().orElseThrow();
        assertTrue(rip.changed());
        assertFalse(rax.changed());
        assertEquals(2, state.stopCount.get());
    }

    @Test
    void stepOutPausesInTheCallerThenRefusesInTheOutermostFrame() {
        open();
        c.runOrRestart();
        assertEquals("helper", state.frames.get(0).function());
        c.stepOut();
        assertTrue(dbg().calls.contains("finish"), dbg().calls.toString());
        assertEquals(SessionState.STOPPED, state.session.get());
        assertEquals(FakeElfBinary.MAIN, state.frames.get(0).staticAddress());
        assertEquals("main", state.frames.get(0).function());
        assertEquals(2, state.stopCount.get());

        c.stepOut();   // main: nothing to return to
        assertEquals(StepOut.OUTERMOST, state.status.get());
        assertTrue(errors.isEmpty(), "a status message, not an error dialog: " + errors);
        assertEquals(SessionState.STOPPED, state.session.get(), "still paused and usable");
        assertEquals(2, state.stopCount.get());
        c.stepInstruction();
        assertEquals(3, state.stopCount.get());
        c.cont();
        assertEquals(SessionState.EXITED, state.session.get());
    }

    @Test
    void stepOutOnlyWhenPaused() {
        open();
        c.stepOut();
        assertTrue(debuggers.isEmpty(), "nothing started");
        assertTrue(state.status.get().startsWith("Cannot step out"), state.status.get());
        c.runOrRestart();
        c.cont();   // exits
        int before = dbg().calls.size();
        c.stepOut();
        assertEquals(before, dbg().calls.size(), dbg().calls.toString());
        assertEquals(SessionState.EXITED, state.session.get());
    }

    @Test
    void continueToExitUpdatesStateAndOutput() {
        open();
        c.runOrRestart();
        c.cont();
        assertEquals(SessionState.EXITED, state.session.get());
        assertNull(state.pc.get());
        assertTrue(state.frames.isEmpty());
        String out = state.output.text();
        assertTrue(out.contains("Hello from the stub debugger"), out);
        assertTrue(out.contains("[Program exited with code 0]"), out);
        assertEquals("Program exited with code 0", state.status.get());
    }

    @Test
    void signalStopProducesACrashReport() {
        open();
        c.runOrRestart();
        dbg().inject(new DebugEvent.Stopped(StopReason.SIGNAL, BASE + 0x1150, Optional.of("SIGSEGV"),
                Optional.of(new SourceLocation("/src/fake.c", 7))));
        CrashReport crash = state.crash.get();
        assertNotNull(crash);
        assertEquals("SIGSEGV", crash.signal());
        assertEquals(0x1150, crash.staticPc());
        assertTrue(crash.pcInsideBinary());
        assertEquals("helper", crash.function());
        assertEquals(Optional.of(new SourceLocation("/src/fake.c", 7)), crash.source());
        assertTrue(crash.instruction().isPresent());
        assertEquals(3, crash.backtrace().size());
        assertTrue(state.status.get().contains("SIGSEGV"), state.status.get());
        c.runOrRestart();
        assertNull(state.crash.get(), "a new run clears the crash");
    }

    @Test
    void staleStopIsIgnoredAfterADifferentDebugger() {
        open();
        c.runOrRestart();
        RecordingDebugger old = dbg();
        open();   // closes the old debugger
        old.inject(new DebugEvent.Stopped(StopReason.BREAKPOINT, BASE + 0x1160, Optional.empty(), Optional.empty()));
        assertEquals(SessionState.IDLE, state.session.get());
        assertNull(state.pc.get());
    }

    // ------------------------------------------------------------------ breakpoints

    @Test
    void breakpointsBeforeRunUseSymbolsAndAfterAStopUseRuntimeAddresses() {
        open();
        c.toggleBreakpoint(FakeElfBinary.HELPER);
        c.toggleBreakpoint(FakeElfBinary.MAIN + 4);
        assertEquals(2, state.breakpoints.size());
        c.runOrRestart();
        List<String> calls = dbg().calls;
        assertTrue(calls.contains("break *helper"), calls.toString());
        assertTrue(calls.contains("break *main+4"), calls.toString());
        assertTrue(calls.indexOf("break *helper") < calls.indexOf("run"), "breakpoints go in before run");

        c.toggleBreakpoint(0x1200);
        assertTrue(calls.contains("break *0x555555555200"), calls.toString());
        c.toggleBreakpoint(FakeElfBinary.HELPER);
        assertTrue(calls.stream().anyMatch(s -> s.startsWith("delete ")), calls.toString());
        assertFalse(c.hasBreakpointAt(FakeElfBinary.HELPER));
    }

    @Test
    void textBreakpointsResolveFunctionNamesAndAddresses() {
        open();
        c.addBreakpoint("main");
        c.addBreakpoint("0x1150");
        c.addBreakpoint("fake.c:12");
        assertTrue(c.hasBreakpointAt(FakeElfBinary.MAIN));
        assertTrue(c.hasBreakpointAt(0x1150));
        assertTrue(state.breakpoints.contains(Breakpoint.location("fake.c:12")));
        c.runOrRestart();
        assertTrue(dbg().calls.contains("break fake.c:12"), dbg().calls.toString());
    }

    // ------------------------------------------------------------------ state guards

    @Test
    void guardsBlockActionsBeforeAFileIsOpen() {
        c.runOrRestart();
        c.stepOver();
        c.cont();
        c.pause();
        c.stop();
        assertTrue(debuggers.isEmpty());
        assertEquals(SessionState.NO_BINARY, state.session.get());
        assertTrue(state.status.get().startsWith("Cannot"), state.status.get());
    }

    @Test
    void guardsBlockStepsWhenNotPausedAndSendNothing() {
        open();
        c.stepOver();
        c.stepInto();
        c.stepInstruction();
        c.cont();
        c.pause();
        c.stop();
        assertTrue(debuggers.isEmpty(), "nothing started");
        c.runOrRestart();
        c.cont();   // exits
        int before = dbg().calls.size();
        c.stepOver();
        c.cont();
        c.pause();
        c.stop();
        assertEquals(before, dbg().calls.size(), "no command reached the debugger: " + dbg().calls);
        assertEquals(SessionState.EXITED, state.session.get());
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    void sessionBecomesRunningOnlyFromTheRunningEvent() {
        DeferredBackground bg = deferred();
        open();
        bg.runAll();
        c.runOrRestart();
        assertEquals(SessionState.STARTING, state.session.get());
        bg.runAll();
        assertEquals(SessionState.STOPPED, state.session.get());

        c.stepOver();
        assertEquals(SessionState.STARTING, state.session.get(), "busy, but not marked running by the controller");
        dbg().inject(new DebugEvent.Running());
        assertEquals(SessionState.RUNNING, state.session.get());
        assertEquals("Running", state.status.get());
        bg.runAll();   // the step itself: Running, then Stopped from the stub
        assertEquals(SessionState.STOPPED, state.session.get());
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    void failedResumeReturnsToPaused() {
        DeferredBackground bg = deferred();
        open();
        bg.runAll();
        c.runOrRestart();
        bg.runAll();
        dbg().stub.close();   // the next command fails
        c.cont();
        assertEquals(SessionState.STARTING, state.session.get());
        bg.runAll();
        assertNotEquals(SessionState.STARTING, state.session.get());
        assertNotEquals(SessionState.RUNNING, state.session.get());
        assertFalse(errors.isEmpty());
    }

    @Test
    void programInputIsWrittenToATempFileForEachRun() {
        open();
        state.programInput.set("42\nsecond line\n");
        c.runOrRestart();
        assertEquals(List.of("42\nsecond line\n"), dbg().stdinContents);
        Path file = dbg().stub.stdin().orElseThrow();

        state.programInput.set("");
        c.runOrRestart();   // restart: the next run reads /dev/null and the old file is deleted
        assertEquals(List.of("42\nsecond line\n", ""), dbg().stdinContents);
        assertTrue(dbg().stub.stdin().isEmpty());
        assertFalse(java.nio.file.Files.exists(file));
        List<String> calls = dbg().calls;
        assertTrue(calls.lastIndexOf("stdin false") < calls.lastIndexOf("run"), calls.toString());

        state.programInput.set("7");
        c.runOrRestart();
        Path last = dbg().stub.stdin().orElseThrow();
        c.shutdown();
        assertFalse(java.nio.file.Files.exists(last), "deleted on shutdown");
    }

    @Test
    void exitClearsRegistersAndStack() {
        open();
        c.runOrRestart();
        assertFalse(state.registers.isEmpty());
        c.cont();   // the stub runs to exit
        assertEquals(SessionState.EXITED, state.session.get());
        assertTrue(state.registers.isEmpty(), "no stale registers");
        assertTrue(state.frames.isEmpty());
        assertNull(state.pc.get());
    }

    @Test
    void pauseIsOnlySentWhileRunning() {
        open();
        c.runOrRestart();
        c.pause();
        assertFalse(dbg().called("interrupt"));
    }

    @Test
    void restartKillsThenRunsAgain() {
        open();
        c.runOrRestart();
        c.runOrRestart();
        List<String> calls = dbg().calls;
        assertEquals(1, debuggers.size(), "same debugger");
        assertTrue(calls.indexOf("kill") > 0 && calls.lastIndexOf("run") > calls.indexOf("kill"), calls.toString());
        assertEquals(SessionState.STOPPED, state.session.get());
    }

    @Test
    void changedArgumentsStartANewDebuggerOnTheNextRun() {
        open();
        state.programArguments.set("one 'two words'");
        c.runOrRestart();
        assertTrue(dbg().calls.contains("start [one, two words]"), dbg().calls.toString());
        c.cont();
        state.programArguments.set("three");
        c.runOrRestart();
        assertEquals(2, debuggers.size());
        assertTrue(dbg().calls.contains("start [three]"));
    }

    @Test
    void badArgumentsShowAnErrorAndDoNotRun() {
        open();
        state.programArguments.set("'unclosed");
        c.runOrRestart();
        assertTrue(debuggers.isEmpty());
        assertEquals(1, errors.size());
    }

    @Test
    void notRunnableFilesCannotRun() {
        binary = new FakeElfBinary(Path.of("/tmp/fake.o"), ElfHeader.ET_REL, false);
        open();
        assertEquals("Relocatable object: it cannot be run", state.notRunnableReason.get());
        c.runOrRestart();
        assertTrue(debuggers.isEmpty());
        assertTrue(state.status.get().contains("Relocatable"), state.status.get());
    }

    @Test
    void unsupportedArchitectureShowsStructureButNoDisassemblyOrRun() {
        binary = new FakeElfBinary(Path.of("/tmp/fake-arm"), ElfHeader.ET_DYN, true, 183);
        open();
        assertSame(binary, state.binary.get(), "structure tabs still get the file");
        assertNull(state.backend.get());
        assertEquals("Disassembly not available for AArch64", state.disassemblyProblem.get());
        assertNotNull(state.notRunnableReason.get());
        assertFalse(state.canRun().get());
        List<DisassemblyBlock> got = new ArrayList<>();
        c.disassemble(FakeElfBinary.MAIN, got::add);
        assertEquals(Optional.of("Disassembly not available for AArch64"), got.get(0).error());
        c.runOrRestart();
        assertTrue(debuggers.isEmpty());
    }

    @Test
    void missingGdbDisablesDebuggingButNotAnalysis() {
        gdbProblem = Optional.of("GDB not found. Install it with: sudo apt install gdb");
        c.checkDebugger();
        assertFalse(state.gdbAvailable.get());
        open();
        assertSame(binary, state.binary.get());
        assertFalse(state.canRun().get());
        c.runOrRestart();
        assertTrue(debuggers.isEmpty());
        assertTrue(state.status.get().contains("GDB not found"), state.status.get());
    }

    @Test
    void fatalErrorMovesToDeadAndRunStartsANewDebugger() {
        open();
        c.runOrRestart();
        dbg().inject(new DebugEvent.Error("GDB exited unexpectedly", true));
        assertEquals(SessionState.DEAD, state.session.get());
        assertEquals("Debugger stopped", errors.get(0).title());
        assertTrue(state.canRun().get());
        dbg().stub.close();   // the real adapter is DEAD after GDB dies
        c.runOrRestart();
        assertEquals(2, debuggers.size());
        assertEquals(SessionState.STOPPED, state.session.get());
    }

    @Test
    void outputEventsReachTheOutputPane() {
        open();
        c.runOrRestart();
        dbg().inject(new DebugEvent.Output("partial "));
        dbg().inject(new DebugEvent.Output("line\nnext\n"));
        assertTrue(state.output.lines().contains("partial line"), state.output.lines().toString());
        assertTrue(state.output.lines().contains("next"));
    }

    @Test
    void shutdownClosesTheDebugger() {
        open();
        c.runOrRestart();
        c.shutdown();
        assertTrue(dbg().called("close"));
    }

    // ------------------------------------------------------------------ sessions (FR8)

    @Test
    void sessionSaveAndRestore(@org.junit.jupiter.api.io.TempDir Path tmp) throws Exception {
        Path bin = tmp.resolve("prog");
        java.nio.file.Files.writeString(bin, "v1");
        binary = new FakeElfBinary(bin, ElfHeader.ET_DYN, true);
        SessionStore store = new SessionStore(tmp.resolve("sessions"));
        c.open(bin);
        c.toggleBreakpoint(FakeElfBinary.HELPER + 3);
        c.addBreakpoint("other.c:9");
        c.goTo(0x1150);
        c.toggleBookmark();
        c.saveSession(store);
        Path file;
        try (var files = java.nio.file.Files.list(store.directory())) {
            file = files.findFirst().orElseThrow();
        }
        List<String> warnings = new ArrayList<>();
        AppController.SessionPrompts prompts = new AppController.SessionPrompts() {
            @Override public Optional<Path> locateBinary(Path missing) { return Optional.empty(); }
            @Override public void warn(String m) { warnings.add(m); }
        };

        c.loadSession(store, file, prompts);
        assertTrue(c.hasBreakpointAt(FakeElfBinary.HELPER + 3));
        assertTrue(state.breakpoints.contains(Breakpoint.location("other.c:9")));
        assertEquals(List.of(0x1150L), state.bookmarks);
        assertEquals(0x1150L, state.currentAddress.get());
        assertTrue(warnings.isEmpty());

        java.nio.file.Files.writeString(bin, "v2: rebuilt");
        c.loadSession(store, file, prompts);
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("changed"), warnings.get(0));
        assertFalse(c.hasBreakpointAt(FakeElfBinary.HELPER + 3), "address breakpoints are not trusted");
        assertTrue(state.breakpoints.contains(Breakpoint.location("fake.c:4")), state.breakpoints.toString());
        assertTrue(state.bookmarks.isEmpty());
    }

    @Test
    void corruptSessionShowsAnError(@org.junit.jupiter.api.io.TempDir Path tmp) throws Exception {
        Path f = tmp.resolve("bad.json");
        java.nio.file.Files.writeString(f, "{ nope");
        c.loadSession(new SessionStore(tmp), f, null);
        assertEquals(1, errors.size());
        assertTrue(errors.get(0).message().contains("corrupt"), errors.get(0).message());
        assertEquals("{ nope", java.nio.file.Files.readString(f));
    }

    // ------------------------------------------------------------------ disassembly and hex

    @Test
    void disassemblyIsPerFunctionAndCached() {
        open();
        List<DisassemblyBlock> got = new ArrayList<>();
        c.disassemble(0x1140, got::add);
        c.disassemble(FakeElfBinary.HELPER, got::add);
        assertEquals(2, got.size());
        DisassemblyBlock b = got.get(0);
        assertTrue(b.error().isEmpty(), b.error().toString());
        assertEquals("helper", b.title());
        assertEquals(FakeElfBinary.HELPER, b.start());
        assertEquals(FakeElfBinary.HELPER + 0x27, b.end());
        assertSame(b, got.get(1), "second request served from the cache");
    }

    @Test
    void disassemblyOfDataOrUnmappedAddressesExplainsWhy() {
        open();
        List<DisassemblyBlock> got = new ArrayList<>();
        c.disassemble(0x4010, got::add);
        c.disassemble(0x9000, got::add);
        assertTrue(got.get(0).error().orElseThrow().contains("not code"));
        assertTrue(got.get(1).error().orElseThrow().contains("not inside any section"));
    }

    @Test
    void hexShowsFileBytesWhenNotRunningAndMemoryWhenPaused() {
        open();
        List<HexBlock> got = new ArrayList<>();
        c.readHex(0x1100, got::add);
        assertFalse(got.get(0).fromMemory());
        assertEquals((byte) 0x90, got.get(0).bytes()[0]);
        c.runOrRestart();
        c.readHex(0x1100, got::add);
        assertTrue(got.get(1).fromMemory());
        assertEquals(AppController.HEX_BYTES, got.get(1).bytes().length);
    }

    @Test
    void gdbLocationForPieAddressWithoutSymbolWaitsForTheLoadBase() {
        open();
        assertEquals(Optional.empty(), c.gdbLocation(Breakpoint.at(0x1010)));
        assertEquals(Optional.of("*helper+2"), c.gdbLocation(Breakpoint.at(FakeElfBinary.HELPER + 2)));
        c.runOrRestart();
        assertEquals(Optional.of("*0x555555555010"), c.gdbLocation(Breakpoint.at(0x1010)));
        assertEquals(OptionalLong.of(0x1010), Breakpoint.at(0x1010).address());
    }
}
