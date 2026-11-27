package edu.mitwpu.bade.app;

import edu.mitwpu.bade.binary.ElfBinary;
import edu.mitwpu.bade.debug.StepOut;
import edu.mitwpu.bade.testutil.Samples;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The controller with the real parser, disassembler and GDB, on real threads: a single "ui"
 * thread stands in for the JavaFX thread, and background jobs run on a pool.
 */
@Tag("integration")
class AppControllerIntegrationTest {
    ExecutorService ui;
    ExecutorService pool;
    AppState state;
    AppController c;
    List<String> errors;

    @BeforeEach
    void setUp() throws Exception {
        ui = Executors.newSingleThreadExecutor(r -> new Thread(r, "test-ui"));
        pool = Executors.newFixedThreadPool(3);
        errors = new CopyOnWriteArrayList<>();
        Background bg = new Background() {
            @Override
            public <T> void submit(String name, Callable<T> work, Consumer<? super T> ok, Consumer<Throwable> fail) {
                pool.execute(() -> {
                    try {
                        T v = work.call();
                        ui.execute(() -> ok.accept(v));
                    } catch (Throwable t) {
                        ui.execute(() -> fail.accept(t));
                    }
                });
            }

            @Override
            public void shutdown() {
                pool.shutdownNow();
            }
        };
        state = onUi(AppState::new);
        c = onUi(() -> new AppController(state, Modules.real(), ui, bg, (t, m, e) -> errors.add(t + ": " + m)));
    }

    @AfterEach
    void tearDown() throws Exception {
        onUi(() -> {
            c.shutdown();
            return null;
        });
        ui.shutdownNow();
    }

    <T> T onUi(Supplier<T> s) throws Exception {
        Future<T> f = ui.submit(s::get);
        return f.get(10, TimeUnit.SECONDS);
    }

    void act(Runnable r) throws Exception {
        onUi(() -> {
            r.run();
            return null;
        });
    }

    void await(String what, Supplier<Boolean> cond) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < end) {
            if (onUi(cond)) {
                return;
            }
            Thread.sleep(50);
        }
        fail("Timed out waiting for " + what + "; session=" + onUi(() -> state.session.get())
                + " status=" + onUi(() -> state.status.get()) + " errors=" + errors);
    }

    ElfBinary open(String sample) throws Exception {
        Path p = Samples.path(sample);
        act(() -> c.open(p));
        await("load", () -> !state.loading.get() && state.binary.get() != null && state.binary.get().path().equals(p));
        return onUi(() -> state.binary.get());
    }

    void awaitSession(SessionState s) throws Exception {
        await(s.name(), () -> state.session.get() == s);
    }

    void breakpointStepAndExit(String sample, boolean pie) throws Exception {
        ElfBinary b = open(sample);
        long factorial = b.symbolByName("factorial").orElseThrow().address();
        act(() -> c.addBreakpoint("factorial"));
        act(c::runOrRestart);
        awaitSession(SessionState.STOPPED);
        assertEquals(factorial, onUi(() -> state.pc.get()), "PC is the static address of factorial");
        assertEquals(factorial, onUi(() -> state.currentAddress.get()));
        long base = onUi(() -> state.loadBase.get());
        assertEquals(pie, base != 0, "load base " + Long.toHexString(base));
        assertEquals(factorial, onUi(() -> state.frames.get(0).staticAddress()));
        assertTrue(onUi(() -> state.frames.get(state.frames.size() - 1).function()).equals("main"));
        assertFalse(onUi(() -> state.registers.isEmpty()));

        act(c::stepOver);
        await("step", () -> state.session.get() == SessionState.STOPPED && state.pc.get() != factorial);
        assertEquals("factorial", onUi(() -> state.currentResolved.get().function()));

        act(c::cont);   // next recursion level hits the breakpoint again: the stack grows
        await("second hit", () -> state.session.get() == SessionState.STOPPED && state.pc.get() == factorial
                && state.frames.size() >= 3);

        act(() -> c.toggleBreakpoint(factorial));
        act(c::cont);
        awaitSession(SessionState.EXITED);
        String out = onUi(() -> state.output.text());
        assertTrue(out.contains("factorial(6) = 720"), out);
        assertTrue(out.contains("[Program exited with code 0]"), out);
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    void pieBreakpointStepAndExit() throws Exception {
        breakpointStepAndExit("factorial", true);
    }

    @Test
    void nonPieBreakpointStepAndExit() throws Exception {
        breakpointStepAndExit("factorial_nopie", false);
    }

    @Test
    void stepOutReturnsToMainAndIsRefusedInMain() throws Exception {
        ElfBinary b = open("factorial");
        long factorial = b.symbolByName("factorial").orElseThrow().address();
        act(() -> c.addBreakpoint("factorial"));
        act(c::runOrRestart);
        await("breakpoint", () -> state.session.get() == SessionState.STOPPED && state.pc.get() == factorial);
        act(() -> c.toggleBreakpoint(factorial));
        await("breakpoint removed", () -> state.breakpoints.isEmpty());

        act(c::stepOut);
        await("back in main", () -> state.session.get() == SessionState.STOPPED && state.stopCount.get() == 2);
        assertEquals("main", onUi(() -> state.currentResolved.get().function()));
        assertEquals(720L, onUi(() -> state.registers.stream().filter(r -> r.name().equals("rax"))
                .findFirst().orElseThrow().value()));

        act(c::stepOut);
        await("refused", () -> StepOut.OUTERMOST.equals(state.status.get()));
        assertEquals(SessionState.STOPPED, onUi(() -> state.session.get()));
        assertTrue(errors.isEmpty(), errors.toString());
        act(c::cont);
        awaitSession(SessionState.EXITED);
        assertTrue(onUi(() -> state.output.text()).contains("factorial(6) = 720"));
    }

    @Test
    void stepOutOfPutsReturnsToMain() throws Exception {
        ElfBinary b = open("infinite_loop");
        act(() -> c.addBreakpoint("puts"));
        act(c::runOrRestart);
        awaitSession(SessionState.STOPPED);
        assertFalse(onUi(() -> state.frames.get(0).insideBinary()), "paused in libc");
        act(c::stepOut);
        await("back in main", () -> state.session.get() == SessionState.STOPPED && state.stopCount.get() == 2);
        assertEquals(b.symbolByName("main").orElseThrow().address(),
                b.symbolAt(onUi(() -> state.pc.get())).orElseThrow().address());
        assertEquals("main", onUi(() -> state.frames.get(0).function()));
        assertTrue(onUi(() -> state.frames.get(0).insideBinary()));
        assertTrue(errors.isEmpty(), errors.toString());
        act(c::stop);
        awaitSession(SessionState.EXITED);
    }

    @Test
    void runTwiceInARow() throws Exception {
        open("factorial");
        for (int i = 0; i < 2; i++) {
            act(c::runOrRestart);
            awaitSession(SessionState.EXITED);
        }
        String out = onUi(() -> state.output.text());
        assertEquals(2, out.split("factorial\\(6\\) = 720", -1).length - 1, out);
    }

    @Test
    void programInputReachesStdin() throws Exception {
        open("reads_stdin");
        act(() -> state.programInput.set("42\n"));
        act(c::runOrRestart);
        awaitSession(SessionState.EXITED);
        assertTrue(onUi(() -> state.output.text()).contains("You entered 42"));
        assertTrue(onUi(() -> state.output.text()).contains("[Program exited with code 0]"));

        act(() -> state.programInput.set(""));
        act(c::runOrRestart);
        await("second exit", () -> state.output.text().contains("[Program exited with code 2]"));
        assertTrue(onUi(() -> state.output.text()).contains("No input (EOF)"));
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    void crashProducesAReport() throws Exception {
        ElfBinary b = open("crash_null");
        act(c::runOrRestart);
        await("crash", () -> state.crash.get() != null);
        CrashReport r = onUi(() -> state.crash.get());
        assertEquals("SIGSEGV", r.signal());
        assertEquals("crash", r.function());
        assertTrue(r.pcInsideBinary());
        assertEquals(b.symbolByName("crash").orElseThrow().address(), b.symbolAt(r.staticPc()).orElseThrow().address());
        assertTrue(r.instruction().isPresent());
        assertTrue(r.source().map(s -> s.file().endsWith("crash_null.c")).orElse(false), r.source().toString());
        assertTrue(r.backtrace().size() >= 2);

        act(c::cont);
        awaitSession(SessionState.EXITED);
        assertTrue(onUi(() -> state.output.text()).contains("[Program terminated]"));
    }

    @Test
    void infiniteLoopCanBePausedAndStopped() throws Exception {
        open("infinite_loop");
        act(c::runOrRestart);
        awaitSession(SessionState.RUNNING);
        Thread.sleep(300);
        long t0 = System.nanoTime();
        act(c::pause);
        awaitSession(SessionState.STOPPED);
        assertTrue(System.nanoTime() - t0 < TimeUnit.SECONDS.toNanos(3));
        act(c::stop);
        awaitSession(SessionState.EXITED);
    }

    @Test
    void sharedLibraryCannotRun() throws Exception {
        open("lib.so");
        assertNotNull(onUi(() -> state.notRunnableReason.get()));
        act(c::runOrRestart);
        Thread.sleep(300);
        assertEquals(SessionState.IDLE, onUi(() -> state.session.get()));
    }

    @Test
    void disassemblyNamesCallTargets() throws Exception {
        ElfBinary b = open("factorial");
        long main = b.symbolByName("main").orElseThrow().address();
        CopyOnWriteArrayList<DisassemblyBlock> got = new CopyOnWriteArrayList<>();
        act(() -> c.disassemble(main, got::add));
        await("disassembly", () -> !got.isEmpty());
        DisassemblyBlock blk = got.get(0);
        assertEquals("main", blk.title());
        assertTrue(blk.instructions().stream().anyMatch(i -> i.branchTarget().isPresent()
                && onUiQuiet(() -> c.targetName(i.branchTarget().getAsLong())).equals("factorial")));
    }

    <T> T onUiQuiet(Supplier<T> s) {
        try {
            return onUi(s);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }
}
