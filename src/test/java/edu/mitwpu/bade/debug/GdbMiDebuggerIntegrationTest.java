package edu.mitwpu.bade.debug;

import edu.mitwpu.bade.arch.ArchBackend;
import edu.mitwpu.bade.arch.RegisterValue;
import edu.mitwpu.bade.arch.StackFrame;
import edu.mitwpu.bade.arch.x86.X86_64Backend;
import edu.mitwpu.bade.binary.ElfBinary;
import edu.mitwpu.bade.binary.ElfParser;
import edu.mitwpu.bade.binary.LineResolver;
import edu.mitwpu.bade.binary.Symbol;
import edu.mitwpu.bade.testutil.Samples;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Every row of BUILD_WORKFLOW 5.5 that does not need the UI, against the real GDB and the samples. */
@Tag("integration")
class GdbMiDebuggerIntegrationTest {
    private static final Duration T = Duration.ofSeconds(15);
    private static final long PIE_BASE = 0x555555554000L;   // fixed by disable-randomization
    private static final ArchBackend X86 = new X86_64Backend();

    @TempDir Path tmp;
    private final List<GdbMiDebugger> opened = new ArrayList<>();
    private final EventRecorder events = new EventRecorder();

    private GdbMiDebugger debugger() {
        return debugger("gdb");
    }

    private GdbMiDebugger debugger(String gdb) {
        GdbMiDebugger d = new GdbMiDebugger(X86, gdb);
        d.addListener(events);
        opened.add(d);
        return d;
    }

    private GdbMiDebugger started(String sample, String... args) throws Exception {
        GdbMiDebugger d = debugger();
        d.start(Samples.path(sample), List.of(args));
        assertEquals(DebugState.READY, d.state());
        return d;
    }

    private static Symbol symbol(Path file, String name) throws Exception {
        ElfBinary b = new ElfParser(x -> LineResolver.NONE).load(file);
        return b.symbolByName(name).orElseThrow();
    }

    @AfterEach
    void closeAll() {
        opened.forEach(GdbMiDebugger::close);
    }

    /** No GDB (or anything else this JVM started) may outlive the tests. */
    @AfterAll
    static void noProcessesLeft() throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        List<ProcessHandle> alive;
        do {
            alive = ProcessHandle.current().descendants().filter(ProcessHandle::isAlive).toList();
            if (alive.isEmpty()) {
                return;
            }
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        fail("Processes still running: " + alive.stream()
                .map(p -> p.pid() + " " + p.info().commandLine().orElse("?")).toList());
    }

    // ---- breakpoints ----

    @Test
    void breakpointAtMissingLocation() throws Exception {
        GdbMiDebugger d = started("hello");
        DebuggerException e1 = assertThrows(DebuggerException.class, () -> d.insertBreakpoint("nosuchfunc"));
        assertEquals("Function \"nosuchfunc\" not defined.", e1.getMessage());
        DebuggerException e2 = assertThrows(DebuggerException.class, () -> d.insertBreakpoint("hello.c:9999"));
        assertEquals("No line 9999 in file \"hello.c\".", e2.getMessage());
        assertEquals(DebugState.READY, d.state());
        int id = d.insertBreakpoint("main");
        d.removeBreakpoint(id);
        d.removeBreakpoint(id);   // GDB accepts deleting a breakpoint twice: removal is idempotent
    }

    // ---- running to exit ----

    @Test
    void runWithoutBreakpointsRunsToExit() throws Exception {
        GdbMiDebugger d = started("hello");
        d.run();
        assertEquals(OptionalInt.of(0), events.await(DebugEvent.Exited.class, T).exitCode());
        assertEquals(DebugState.EXITED, d.state());
        assertTrue(events.output().contains("Hello, BADE!\nhelper(20) = 41\n"), events.output());
    }

    @Test
    void nonZeroExitCodeAndStdinFromDevNull() throws Exception {
        GdbMiDebugger d = started("reads_stdin");
        d.run();
        assertEquals(OptionalInt.of(2), events.await(DebugEvent.Exited.class, T).exitCode());
        assertTrue(events.output().contains("No input (EOF)"), events.output());
    }

    @Test
    void programInputFileIsStdinOnTheNextRun() throws Exception {
        Path input = tmp.resolve("input with space.txt");
        Files.writeString(input, "42\n");
        GdbMiDebugger d = started("reads_stdin");
        d.setStdin(Optional.of(input));
        d.run();
        assertEquals(OptionalInt.of(0), events.await(DebugEvent.Exited.class, T).exitCode());
        assertTrue(events.output().contains("You entered 42"), events.output());

        d.setStdin(Optional.empty());   // back to /dev/null on the next run
        d.run();
        assertEquals(OptionalInt.of(2), events.await(DebugEvent.Exited.class, T).exitCode());
        assertTrue(events.output().contains("No input (EOF)"), events.output());

        assertThrows(DebuggerException.class, () -> d.setStdin(Optional.of(tmp.resolve("missing.txt"))));
    }

    // ---- signals ----

    @Test
    void crashNullStopsWithSigsegv() throws Exception {
        GdbMiDebugger d = started("crash_null");
        d.run();
        DebugEvent.Stopped s = events.await(DebugEvent.Stopped.class, T);
        assertEquals(StopReason.SIGNAL, s.reason());
        assertEquals("SIGSEGV", s.signal().orElseThrow());
        assertTrue(s.source().orElseThrow().file().endsWith("crash_null.c"));
        assertEquals(5, s.source().get().line());
        assertEquals(DebugState.STOPPED, d.state());

        // PIE: runtime pc minus the load base lands inside the static range of crash().
        assertEquals(OptionalLong.of(PIE_BASE), d.loadBase());
        Symbol crash = symbol(Samples.path("crash_null"), "crash");
        long staticPc = s.pc() - d.loadBase().getAsLong();
        assertTrue(staticPc >= crash.address() && staticPc < crash.address() + crash.size(),
                Long.toHexString(staticPc));

        List<RegisterValue> regs = d.readRegisters();
        assertEquals(X86.generalRegisters(), regs.stream().map(RegisterValue::name).toList());
        assertEquals(s.pc(), regs.stream().filter(r -> r.name().equals(X86.pcRegister())).findFirst()
                .orElseThrow().value());
        List<StackFrame> bt = d.backtrace(50);
        assertEquals(List.of("crash", "main"), bt.stream().map(StackFrame::function).toList().subList(0, 2));
        assertFalse(d.lastBacktraceTruncated());
        assertTrue(d.readMemory(s.pc(), 16).length == 16);
        assertThrows(DebuggerException.class, d::run, "run is not allowed while stopped");
    }

    @Test
    void divzeroAndAbort() throws Exception {
        GdbMiDebugger d1 = started("divzero");
        d1.run();
        DebugEvent.Stopped fpe = events.await(DebugEvent.Stopped.class, T);
        assertEquals(StopReason.SIGNAL, fpe.reason());
        assertEquals("SIGFPE", fpe.signal().orElseThrow());
        assertTrue(fpe.source().orElseThrow().file().endsWith("divzero.c"));
        d1.close();

        GdbMiDebugger d2 = started("abort");
        d2.run();
        DebugEvent.Stopped abrt = events.await(DebugEvent.Stopped.class, T);
        assertEquals(StopReason.SIGNAL, abrt.reason());
        assertEquals("SIGABRT", abrt.signal().orElseThrow());
        assertTrue(d2.backtrace(20).stream().anyMatch(f -> f.function().equals("main")));
    }

    @Test
    void continueAfterFatalSignalTerminates() throws Exception {
        GdbMiDebugger d = started("crash_null");
        d.run();
        events.await(DebugEvent.Stopped.class, T);
        d.cont();
        DebugEvent.Exited x = events.await(DebugEvent.Exited.class, T);
        assertTrue(x.exitCode().isEmpty());
        assertTrue(events.output().contains("Program terminated with signal SIGSEGV"), events.output());
        assertEquals(DebugState.EXITED, d.state());
    }

    @Test
    void stackOverflowGivesTruncatedBacktraceQuickly() throws Exception {
        GdbMiDebugger d = started("stack_overflow");
        d.run();
        DebugEvent.Stopped s = events.await(DebugEvent.Stopped.class, Duration.ofSeconds(30));
        assertEquals("SIGSEGV", s.signal().orElseThrow());
        long t0 = System.nanoTime();
        List<StackFrame> bt = d.backtrace(200);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertEquals(200, bt.size());
        assertTrue(d.lastBacktraceTruncated());
        assertTrue(bt.stream().allMatch(f -> f.function().equals("recurse")));
        assertTrue(ms < 5000, "backtrace took " + ms + " ms");
    }

    // ---- interrupt ----

    @Test
    void interruptInfiniteLoopWithinTwoSeconds() throws Exception {
        GdbMiDebugger d = started("infinite_loop");
        d.run();
        events.await(DebugEvent.Output.class, o -> o.text().contains("Looping forever"), T);
        assertEquals(DebugState.RUNNING, d.state());
        assertThrows(DebuggerException.class, () -> d.insertBreakpoint("main"), "press Pause first");
        long t0 = System.nanoTime();
        d.interrupt();
        DebugEvent.Stopped s = events.await(DebugEvent.Stopped.class, Duration.ofSeconds(2));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertEquals(StopReason.INTERRUPTED, s.reason());
        assertTrue(ms <= 2000, "took " + ms + " ms");
        assertTrue(s.source().orElseThrow().file().endsWith("infinite_loop.c"));
        d.cont();
        d.kill();
        assertTrue(events.await(DebugEvent.Exited.class, T).exitCode().isEmpty());
        assertEquals(DebugState.EXITED, d.state());
    }

    // ---- step out (finish) ----

    @Test
    void stepOutOfFactorialReturnsTheResultToMain() throws Exception {
        GdbMiDebugger d = started("factorial");
        int bp = d.insertBreakpoint("factorial");
        d.run();
        DebugEvent.Stopped hit = events.await(DebugEvent.Stopped.class, T);
        assertEquals(StopReason.BREAKPOINT, hit.reason());
        assertEquals(List.of("factorial", "main"), d.backtrace(10).stream().map(StackFrame::function).toList());
        d.removeBreakpoint(bp);   // otherwise the recursive call stops at the breakpoint first

        d.stepOut();
        events.await(DebugEvent.Running.class, T);
        DebugEvent.Stopped out = events.await(DebugEvent.Stopped.class, T);
        assertEquals(StopReason.STEP, out.reason());
        assertTrue(out.source().orElseThrow().file().endsWith("factorial.c"));
        assertEquals(12, out.source().orElseThrow().line(), "back on the call line in main");
        assertEquals("main", d.backtrace(1).get(0).function());
        assertEquals(720L, register(d, "rax"), "factorial(6) is returned in rax");

        // main is the outermost frame: refused, still paused, and the session keeps working.
        StepOut.OutermostFrameException e = assertThrows(StepOut.OutermostFrameException.class, d::stepOut);
        assertEquals(StepOut.OUTERMOST, e.getMessage());
        assertEquals(DebugState.STOPPED, d.state());
        assertEquals("main", d.backtrace(1).get(0).function());
        d.stepOver();
        assertEquals(StopReason.STEP, events.await(DebugEvent.Stopped.class, T).reason());
        d.cont();
        assertEquals(OptionalInt.of(0), events.await(DebugEvent.Exited.class, T).exitCode());
        assertTrue(events.output().contains("factorial(6) = 720"), events.output());
    }

    @Test
    void stepOutOfPutsInLibcReturnsToMain() throws Exception {
        GdbMiDebugger d = started("infinite_loop");
        d.insertBreakpoint("puts");
        d.run();
        assertEquals(StopReason.BREAKPOINT, events.await(DebugEvent.Stopped.class, T).reason());
        List<StackFrame> inLibc = d.backtrace(10);
        assertNotEquals("main", inLibc.get(0).function(), "paused inside puts: " + inLibc);
        assertEquals("main", inLibc.get(1).function(), inLibc.toString());

        d.stepOut();
        DebugEvent.Stopped out = events.await(DebugEvent.Stopped.class, T);
        assertEquals(StopReason.STEP, out.reason());
        assertEquals("main", d.backtrace(1).get(0).function());
        assertEquals(inLibc.get(1).address(), out.pc(), "stopped at the return address in main");
        assertTrue(out.source().orElseThrow().file().endsWith("infinite_loop.c"));
        d.kill();
        events.await(DebugEvent.Exited.class, T);
    }

    private static long register(GdbMiDebugger d, String name) throws DebuggerException {
        return d.readRegisters().stream().filter(r -> r.name().equals(name)).findFirst().orElseThrow().value();
    }

    // ---- stepping, memory, restart ----

    @Test
    void steppingAndRestart() throws Exception {
        GdbMiDebugger d = started("factorial");
        d.insertBreakpoint("factorial");
        d.run();
        events.await(DebugEvent.Running.class, T);
        DebugEvent.Stopped b1 = events.await(DebugEvent.Stopped.class, T);
        assertEquals(StopReason.BREAKPOINT, b1.reason());
        assertEquals(5, b1.source().orElseThrow().line());

        d.stepOver();
        events.await(DebugEvent.Running.class, T);
        DebugEvent.Stopped s1 = events.await(DebugEvent.Stopped.class, T);
        assertEquals(StopReason.STEP, s1.reason());
        assertNotEquals(5, s1.source().orElseThrow().line());
        d.stepInstruction();
        DebugEvent.Stopped s2 = events.await(DebugEvent.Stopped.class, T);
        assertEquals(StopReason.STEP, s2.reason());
        assertNotEquals(s1.pc(), s2.pc());
        d.cont();
        events.await(DebugEvent.Stopped.class, x -> x.reason() == StopReason.BREAKPOINT, T);
        assertEquals(List.of("factorial", "factorial", "main"),
                d.backtrace(10).stream().map(StackFrame::function).toList());
        d.stepInto();
        assertEquals(StopReason.STEP, events.await(DebugEvent.Stopped.class, T).reason());

        DebuggerException mem = assertThrows(DebuggerException.class, () -> d.readMemory(0x10, 16));
        assertTrue(mem.getMessage().startsWith("Cannot read memory at 0x10"), mem.getMessage());
        assertEquals(65536, d.readMemory(0x7ffffffde000L, 1 << 20).length, "capped at 64 KB");
        assertEquals(OptionalLong.of(PIE_BASE), d.loadBase());

        // Restart: kill, then run again; breakpoints are kept.
        d.kill();
        events.await(DebugEvent.Exited.class, T);
        d.run();
        assertEquals(StopReason.BREAKPOINT, events.await(DebugEvent.Stopped.class, T).reason());
    }

    @Test
    void nonPieLoadBaseIsZero() throws Exception {
        GdbMiDebugger d = started("factorial_nopie");
        d.insertBreakpoint("factorial");
        d.run();
        DebugEvent.Stopped s = events.await(DebugEvent.Stopped.class, T);
        assertEquals(OptionalLong.of(0), d.loadBase());
        Symbol f = symbol(Samples.path("factorial_nopie"), "factorial");
        assertTrue(s.pc() >= f.address() && s.pc() < f.address() + f.size(), "static == runtime");
    }

    // ---- arguments and paths ----

    @Test
    void argumentsReachArgvUnchanged() throws Exception {
        List<String> args = List.of("a b", "q\"x", "it's", "$HOME", "*", "back\\slash", "", "  two  spaces ");
        GdbMiDebugger d = started("args", args.toArray(String[]::new));
        d.run();
        events.await(DebugEvent.Exited.class, T);
        String out = events.output();
        assertTrue(out.contains("argc=" + (args.size() + 1)), out);
        for (int i = 0; i < args.size(); i++) {
            assertTrue(out.contains("argv[" + (i + 1) + "]=[" + args.get(i) + "]\n"), "arg " + i + " in " + out);
        }
        assertThrows(DebuggerException.class, () -> debugger().start(Samples.path("args"), List.of("a\nb")));
    }

    @Test
    void pathWithSpaces() throws Exception {
        Path dir = Files.createDirectories(tmp.resolve("dir with spaces"));
        Path copy = Files.copy(Samples.path("hello"), dir.resolve("hello copy"), StandardCopyOption.COPY_ATTRIBUTES);
        GdbMiDebugger d = debugger();
        d.start(copy, List.of("x y"));
        d.insertBreakpoint("main");
        d.run();
        DebugEvent.Stopped s = events.await(DebugEvent.Stopped.class, T);
        assertEquals(StopReason.BREAKPOINT, s.reason());
        assertEquals(OptionalLong.of(PIE_BASE), d.loadBase(), "mapping with spaces in its path");
        d.cont();
        assertEquals(OptionalInt.of(0), events.await(DebugEvent.Exited.class, T).exitCode());
        assertTrue(events.output().contains("Hello, BADE!"));
    }

    @Test
    void notExecutable() throws Exception {
        Path copy = Files.copy(Samples.path("hello"), tmp.resolve("noexec"));
        Files.setPosixFilePermissions(copy, PosixFilePermissions.fromString("rw-r--r--"));
        GdbMiDebugger d = debugger();
        d.start(copy, List.of());
        DebuggerException e = assertThrows(DebuggerException.class, d::run);
        assertEquals("Permission denied: make the file executable (chmod +x)", e.getMessage());
        assertEquals(DebugState.READY, d.state());
    }

    @Test
    void sharedLibraryAndObjectCannotRun() throws Exception {
        for (String sample : List.of("lib.so", "hello.o")) {
            GdbMiDebugger d = started(sample);
            DebuggerException e = assertThrows(DebuggerException.class, d::run);
            assertEquals("This file cannot be run", e.getMessage());
            assertEquals(DebugState.READY, d.state());
            d.close();
        }
    }

    // ---- GDB failures ----

    @Test
    void gdbNotFound() {
        GdbMiDebugger d = debugger("gdb-not-installed-xyz");
        GdbNotFoundException e = assertThrows(GdbNotFoundException.class,
                () -> d.start(Samples.path("hello"), List.of()));
        assertEquals("GDB not found. Install it with: sudo apt install gdb", e.getMessage());
        assertEquals(DebugState.NOT_STARTED, d.state());
    }

    @Test
    void gdbKilledExternally() throws Exception {
        GdbMiDebugger d = started("hello");
        d.insertBreakpoint("main");
        d.run();
        events.await(DebugEvent.Stopped.class, T);
        long inferior = d.inferiorPid().orElseThrow();
        ProcessHandle.of(d.gdbPid().orElseThrow()).orElseThrow().destroyForcibly();
        DebugEvent.Error err = events.await(DebugEvent.Error.class, e -> e.fatal(), Duration.ofSeconds(5));
        assertEquals("GDB exited unexpectedly", err.message());
        assertEquals(DebugState.DEAD, d.state());
        long t0 = System.nanoTime();
        DebuggerException e = assertThrows(DebuggerException.class, d::cont);
        assertTrue(e.getMessage().contains("restart the debugger"), e.getMessage());
        assertTrue(System.nanoTime() - t0 < 1_000_000_000L, "no hang");
        d.close();
        assertFalse(ProcessHandle.of(inferior).map(ProcessHandle::isAlive).orElse(false), "inferior gone");
    }

    @Test
    void commandTimeoutIsReported() throws Exception {
        Path fake = tmp.resolve("silent-gdb");
        Files.writeString(fake, "#!/bin/sh\nexec sleep 60\n");
        Files.setPosixFilePermissions(fake, PosixFilePermissions.fromString("rwx------"));
        GdbMiDebugger d = debugger(fake.toString());
        DebuggerException e = assertThrows(DebuggerException.class, () -> d.start(Samples.path("hello"), List.of()));
        assertEquals("GDB did not respond to -gdb-set confirm off", e.getMessage());
        DebugEvent.Error err = events.await(DebugEvent.Error.class, Duration.ofSeconds(2));
        assertFalse(err.fatal());
        assertEquals(DebugState.NOT_STARTED, d.state());
    }

    @Test
    void fallsBackToMi2WhenMi3IsRejected() throws Exception {
        Path fake = tmp.resolve("old-gdb");
        Files.writeString(fake, "#!/bin/sh\ncase \"$1\" in --interpreter=mi3) "
                + "echo \"Interpreter \\`mi3' unrecognized\" >&2; exit 1;; esac\nexec gdb \"$@\"\n");
        Files.setPosixFilePermissions(fake, PosixFilePermissions.fromString("rwx------"));
        GdbMiDebugger d = debugger(fake.toString());
        d.start(Samples.path("hello"), List.of());
        d.run();
        assertEquals(OptionalInt.of(0), events.await(DebugEvent.Exited.class, T).exitCode());
    }

    // ---- output, concurrency, shutdown ----

    @Test
    void chattyProgramOutputIsBatched() throws Exception {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 10_000; i++) {
            text.append(String.format("line-%05d %s%n", i, "x".repeat(90)));
        }
        assertTrue(text.length() >= 1_000_000);
        Path big = Files.writeString(tmp.resolve("big.txt"), text);
        Path cat = Path.of("/usr/bin/cat");
        GdbMiDebugger d = debugger();
        d.start(cat, List.of(big.toString()));
        long t0 = System.nanoTime();
        d.run();
        events.await(DebugEvent.Exited.class, Duration.ofSeconds(30));
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(events.output().contains(text), "all output arrives, in order");
        long outputs = events.timed().stream().filter(t -> t.event() instanceof DebugEvent.Output).count();
        long others = events.events().size();
        assertTrue(outputs <= elapsedMs / 50 + others + 3,
                outputs + " Output events in " + elapsedMs + " ms (" + others + " other events)");
    }

    @Test
    void concurrentCommandsAreSerialized() throws Exception {
        GdbMiDebugger d = started("hello");
        Set<Integer> ids = Collections.synchronizedSet(new HashSet<>());
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch go = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            String loc = t % 2 == 0 ? "main" : "helper";
            Thread th = new Thread(() -> {
                try {
                    go.await();
                    for (int i = 0; i < 15; i++) {
                        ids.add(d.insertBreakpoint(loc));
                    }
                } catch (Throwable e) {
                    failure.set(e);
                }
            });
            th.start();
            threads.add(th);
        }
        go.countDown();
        for (Thread th : threads) {
            th.join(20_000);
        }
        assertNull(failure.get());
        assertEquals(60, ids.size(), "every reply matched to its own command");
    }

    @Test
    void closeWhileRunningEndsTheProcessTree() throws Exception {
        GdbMiDebugger d = started("infinite_loop");
        d.run();
        events.await(DebugEvent.Output.class, o -> o.text().contains("Looping forever"), T);
        ProcessHandle gdb = ProcessHandle.of(d.gdbPid().orElseThrow()).orElseThrow();
        ProcessHandle inferior = ProcessHandle.of(d.inferiorPid().orElseThrow()).orElseThrow();
        long t0 = System.nanoTime();
        d.close();
        while ((gdb.isAlive() || inferior.isAlive()) && System.nanoTime() - t0 < 3_000_000_000L) {
            Thread.sleep(20);
        }
        assertFalse(gdb.isAlive(), "gdb alive after close");
        assertFalse(inferior.isAlive(), "inferior alive after close");
        assertEquals(DebugState.DEAD, d.state());
        d.close();
    }

    @Test
    void stateGuardsDoNotContactGdb() throws Exception {
        GdbMiDebugger d = debugger();
        assertTrue(assertThrows(DebuggerException.class, d::run).getMessage().contains("no program is loaded"));
        assertThrows(DebuggerException.class, () -> d.insertBreakpoint("main"));
        assertNull(d.gdbPid().isPresent() ? "gdb started" : null);
        d.start(Samples.path("hello"), List.of());
        for (Executable call : List.<Executable>of(d::cont, d::stepOver, d::stepInto, d::stepInstruction, d::stepOut,
                d::interrupt, d::kill, d::readRegisters, () -> d.backtrace(5), () -> d.readMemory(0, 4))) {
            DebuggerException e = assertThrows(DebuggerException.class, call::run);
            assertTrue(e.getMessage().contains("press Run first"), e.getMessage());
        }
        assertThrows(DebuggerException.class, () -> d.start(Samples.path("hello"), List.of()));
        assertEquals(DebugState.READY, d.state());
    }

    @FunctionalInterface
    interface Executable {
        void run() throws Exception;
    }
}
