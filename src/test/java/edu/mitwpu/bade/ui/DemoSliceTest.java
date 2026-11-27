package edu.mitwpu.bade.ui;

import edu.mitwpu.bade.app.SessionState;
import edu.mitwpu.bade.binary.ElfBinary;
import edu.mitwpu.bade.testutil.Samples;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Phase 7: the demo slice (Checkpoints A-D) and the demo script, in the real window with the
 * real modules and GDB. One app instance for the whole class: nothing is restarted between steps.
 * Run with {@code mvn verify -Pdemo}; screenshots go to {@code target/demo-shots/}.
 */
@Tag("demo")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DemoSliceTest {
    UiDriver ui;

    @BeforeAll
    void startApp() throws Exception {
        assumeTrue(System.getenv("DISPLAY") != null || System.getenv("WAYLAND_DISPLAY") != null,
                "needs a desktop session");
        ui = UiDriver.start();
    }

    /** The window opens on the real desktop; undo any resizing or minimizing by the window manager. */
    @org.junit.jupiter.api.BeforeEach
    void restoreWindow() throws Exception {
        ui.fx(() -> {
            ui.stage.setIconified(false);
            ui.stage.setMaximized(false);
            ui.stage.setWidth(1400);
            ui.stage.setHeight(860);
            ui.stage.toFront();
        });
        Thread.sleep(200);
    }

    @AfterAll
    void stopApp() throws Exception {
        if (ui != null) {
            ui.stop();
        }
        Thread.sleep(500);
        List<String> left = ProcessHandle.allProcesses()
                .filter(h -> h.info().command().map(c -> c.endsWith("/gdb")).orElse(false))
                .filter(h -> h.info().arguments().map(x -> String.join(" ", x).contains("--interpreter=mi")).orElse(false))
                .map(h -> h.pid() + " " + h.info().commandLine().orElse("")).toList();
        assertEquals(List.of(), left, "a gdb process outlived the app");
    }

    // ------------------------------------------------------------------ Checkpoint A

    @Test
    @Order(1)
    void checkpointA_structureAndDisassembly() throws Exception {
        ui.open(Samples.path("factorial"));
        ElfBinary b = ui.get(() -> ui.state.binary.get());

        ui.selectTab("Header");
        String header = ui.tabText("Header");
        assertTrue(header.contains("x86-64"), header);
        assertTrue(header.contains("DYN (position-independent executable)"), header);
        assertTrue(header.contains(String.format("0x%x", b.header().entry())), header);
        ui.screenshot("A-header");

        ui.selectTab("Sections");
        ui.screenshot("A-sections");

        ui.clickFunction("factorial");
        long factorial = b.symbolByName("factorial").orElseThrow().address();
        ui.await("factorial disassembled", () -> ui.state.currentAddress.get() == factorial);
        ui.await("table filled", () -> !ui.disassembly().getItems().isEmpty()
                && ui.disassembly().getItems().get(0).address() == factorial);
        assertTrue(ui.disassemblyTitle().startsWith("factorial"), ui.disassemblyTitle());

        List<String> mnemonics = ui.disassemblyColumn("Mnemonic");
        List<String> targets = ui.disassemblyColumn("Symbol / target");
        int call = mnemonics.indexOf("call");
        assertTrue(call >= 0, mnemonics.toString());
        assertEquals("factorial", targets.get(call), "the recursive call is named");
        assertTrue(ui.statusBar().contains("factorial"), ui.statusBar());
        ui.screenshot("A-functions-factorial");

        // main's call targets are named too (factorial and printf@plt)
        ui.clickFunction("main");
        ui.await("main shown", () -> ui.state.currentAddress.get() == b.symbolByName("main").orElseThrow().address()
                && ui.titleNow().startsWith("main"));
        List<String> mainTargets = ui.disassemblyColumn("Symbol / target");
        assertTrue(mainTargets.contains("factorial"), mainTargets.toString());
        assertTrue(mainTargets.stream().anyMatch(t -> t.startsWith("printf")), mainTargets.toString());
        ui.screenshot("A-main");
        assertEquals(SessionState.IDLE, ui.get(() -> ui.state.session.get()));
    }

    // ------------------------------------------------------------------ Checkpoint B

    /** Waits for the next stop after an action, and checks the PC row is highlighted. */
    long stopAfter(String button) throws Exception {
        int before = ui.get(() -> ui.state.stopCount.get());
        ui.press(button);
        ui.await("stop after " + button, () -> ui.state.stopCount.get() > before
                && ui.state.session.get() == SessionState.STOPPED);
        long pc = ui.get(() -> ui.state.pc.get());
        assertEquals(pc, (long) ui.get(() -> ui.state.currentAddress.get()), "the view follows the PC");
        ui.await("PC row highlighted", () -> ui.highlightedPcRowNow().equals(java.util.Optional.of(pc)));
        return pc;
    }

    @Test
    @Order(2)
    void checkpointB_breakpointRunAndStep() throws Exception {
        ui.open(Samples.path("factorial"));
        ElfBinary b = ui.get(() -> ui.state.binary.get());
        long factorial = b.symbolByName("factorial").orElseThrow().address();
        ui.clickFunction("factorial");
        ui.await("factorial shown", () -> !ui.disassembly().getItems().isEmpty()
                && ui.disassembly().getItems().get(0).address() == factorial);
        ui.clickGutter(factorial);
        ui.await("breakpoint set", () -> ui.controller.hasBreakpointAt(factorial));

        long pc = stopAfter("Run");
        assertEquals(factorial, pc);
        assertEquals("Restart", ui.get(() -> ui.button("Restart").getText()));
        assertFalse(ui.get(() -> ui.state.registers.isEmpty()));
        assertTrue(ui.get(() -> ui.state.registers.stream().anyMatch(r -> r.name().equals("rip"))));
        assertEquals(List.of("factorial", "main"), ui.get(() -> ui.state.frames.stream()
                .map(f -> f.function()).toList()));
        String status = ui.statusBar();
        assertTrue(status.contains("Paused") && status.contains("factorial.c:4"), status);
        assertTrue(status.contains("Runtime 0x5555"), status);
        ui.screenshot("B-breakpoint-hit");

        long p1 = stopAfter("Step Over");
        assertNotEquals(pc, p1);
        long p2 = stopAfter("Step Instr");
        assertNotEquals(p1, p2);
        // Step Into until the recursive call enters factorial again: the stack grows.
        int depth = ui.get(() -> ui.state.frames.size());
        for (int i = 0; i < 20 && ui.get(() -> ui.state.frames.size()) <= depth; i++) {
            stopAfter("Step Into");
        }
        assertEquals(depth + 1, (int) ui.get(() -> ui.state.frames.size()), "stepped into the recursion");
        assertEquals("factorial", ui.get(() -> ui.state.currentResolved.get().function()));
        ui.screenshot("B-stepped-into-recursion");

        stopAfter("Continue");   // the breakpoint again, one level deeper
        assertEquals(factorial, (long) ui.get(() -> ui.state.pc.get()));
        assertTrue(ui.get(() -> ui.state.frames.size()) >= depth + 2);
        assertTrue(ui.get(() -> ui.state.registers.stream().anyMatch(r -> r.changed())),
                "changed registers are marked");
        ui.screenshot("B-deeper");

        // Step Out returns to the calling factorial: one frame fewer (breakpoint removed first,
        // or the recursive call inside would stop at it).
        ui.clickGutter(factorial);
        ui.await("breakpoint removed", () -> !ui.controller.hasBreakpointAt(factorial));
        int deep = ui.get(() -> ui.state.frames.size());
        stopAfter("Step Out");
        assertEquals(deep - 1, (int) ui.get(() -> ui.state.frames.size()), "returned to the caller");
        assertEquals("factorial", ui.get(() -> ui.state.currentResolved.get().function()));
        ui.screenshot("B-step-out");

        ui.press("Stop");
        ui.awaitSession(SessionState.EXITED);
    }

    // ------------------------------------------------------------------ Checkpoint C

    @Test
    @Order(3)
    void checkpointC_sourceCrashAndPause() throws Exception {
        // Source line for the current address
        ui.open(Samples.path("factorial"));
        ui.clickFunction("factorial");
        ui.selectTab("Source");
        ui.await("source shown", () -> {
            String t = UiDriver.allText(ui.tab("Source").getContent());
            return t.contains("factorial.c:4");
        });

        // crash_null: Run lands on the Crash tab
        ui.open(Samples.path("crash_null"));
        ElfBinary b = ui.get(() -> ui.state.binary.get());
        ui.press("Run");
        ui.await("crash report", () -> ui.state.crash.get() != null);
        ui.await("Crash tab selected", () -> ui.tabPaneWith("Crash").getSelectionModel().getSelectedItem().getText().equals("Crash"));
        String crash = ui.tabText("Crash");
        assertTrue(crash.contains("SIGSEGV"), crash);
        assertTrue(crash.contains("In crash"), crash);
        assertTrue(crash.contains("mov dword ptr [rax], 0x2a"), crash);
        assertTrue(crash.matches("(?s).*Source: .*crash_null\\.c:5.*"), crash);
        assertTrue(ui.get(() -> ui.state.crash.get().backtrace().size()) >= 2);
        long crashFn = b.symbolByName("crash").orElseThrow().address();
        assertEquals(crashFn, (long) ui.get(() -> b.symbolAt(ui.state.pc.get()).orElseThrow().address()));
        assertTrue(ui.highlightedPcRow().isPresent(), "faulting instruction highlighted");
        ui.screenshot("C-crash");

        // infinite_loop: Pause (opening it while the crash is paused asks first)
        ui.open(Samples.path("infinite_loop"));
        ui.press("Run");
        ui.awaitSession(SessionState.RUNNING);
        assertTrue(ui.enabled("Pause"));
        assertFalse(ui.enabled("Step Over"));
        Thread.sleep(500);
        long t0 = System.nanoTime();
        ui.press("Pause");
        ui.awaitSession(SessionState.STOPPED);
        assertTrue(System.nanoTime() - t0 < java.util.concurrent.TimeUnit.SECONDS.toNanos(2), "paused within 2 s");
        assertTrue(ui.statusBar().contains("main"), ui.statusBar());
        assertEquals("Source", ui.selectedTab("Crash"), "an old crash does not stay on screen");
        ui.screenshot("C-paused-loop");
        ui.press("Stop");
        ui.awaitSession(SessionState.EXITED);
    }

    // ------------------------------------------------------------------ Checkpoint D

    @Test
    @Order(4)
    void checkpointD_nonPieAndHandWrittenAssembly() throws Exception {
        // factorial_nopie: static and runtime addresses are the same
        ui.open(Samples.path("factorial_nopie"));
        ElfBinary b = ui.get(() -> ui.state.binary.get());
        assertTrue(ui.tabText("Header").contains("EXEC (executable)"));
        long factorial = b.symbolByName("factorial").orElseThrow().address();
        long main = b.symbolByName("main").orElseThrow().address();
        assertTrue(factorial >= 0x400000, "non-PIE link address");
        ui.clickFunction("factorial");
        ui.await("factorial shown", () -> !ui.disassembly().getItems().isEmpty()
                && ui.disassembly().getItems().get(0).address() == factorial);
        ui.clickGutter(factorial);
        long pc = stopAfter("Run");
        assertEquals(factorial, pc);
        assertEquals(0L, (long) ui.get(() -> ui.state.loadBase.get()));
        String status = ui.statusBar();
        assertTrue(status.contains(String.format("VA 0x%x", factorial)) && status.contains(String.format("Runtime 0x%x", factorial)),
                status);
        long rip = ui.get(() -> ui.state.registers.stream().filter(r -> r.name().equals("rip")).findFirst().orElseThrow().value());
        assertEquals(factorial, rip, "rip is the static address");
        long caller = ui.get(() -> ui.state.frames.get(1).staticAddress());
        assertEquals("main", ui.get(() -> b.symbolAt(caller).orElseThrow().name()));
        assertTrue(caller > main && caller < main + 0x40);
        stopAfter("Step Over");
        ui.screenshot("D-nopie");
        ui.clickGutter(factorial);   // remove it (the PC row is on screen)
        ui.await("breakpoint removed", () -> !ui.controller.hasBreakpointAt(factorial));
        ui.press("Continue");
        ui.awaitSession(SessionState.EXITED);
        assertTrue(ui.get(() -> ui.state.output.text()).contains("factorial(6) = 720"));

        // asm_hello: no libc, no main; starts at _start
        ui.open(Samples.path("asm_hello"));
        ElfBinary asm = ui.get(() -> ui.state.binary.get());
        long start = asm.header().entry();
        assertEquals(start, asm.symbolByName("_start").orElseThrow().address());
        assertEquals(start, (long) ui.get(() -> ui.state.currentAddress.get()), "opens at the entry point");
        ui.await("_start shown", () -> ui.titleNow().startsWith("_start"));
        assertEquals(List.of("mov", "mov", "lea", "mov", "syscall", "mov", "xor", "syscall"),
                ui.disassemblyColumn("Mnemonic"));
        ui.clickGutter(start);
        assertEquals(start, stopAfter("Run"));
        assertEquals(0L, (long) ui.get(() -> ui.state.loadBase.get()));
        List<Long> addrs = ui.get(() -> ui.disassembly().getItems().stream().map(x -> x.address()).toList());
        for (int i = 1; i <= 4; i++) {
            assertEquals(addrs.get(i), (Long) stopAfter("Step Instr"), "instruction " + i);
        }
        stopAfter("Step Instr");   // over the write syscall
        ui.await("program output", () -> ui.state.output.text().contains("Hello from assembly"));
        ui.screenshot("D-asm");
        ui.press("Continue");
        ui.awaitSession(SessionState.EXITED);
        assertTrue(ui.get(() -> ui.state.output.text()).contains("[Program exited with code 0]"));
    }

    // ------------------------------------------------------------------ the demo script, twice

    @Test
    @Order(5)
    void demoScriptRunsTwiceWithoutRestartingTheApp() throws Exception {
        for (int round = 1; round <= 2; round++) {
            demoScript(round);
        }
        assertTrue(ui.uncaught.isEmpty(), ui.uncaught.toString());
    }

    private void demoScript(int round) throws Exception {
        String r = "demo" + round + "-";

        // 2. Open factorial: header, sections, functions; click factorial
        ui.open(Samples.path("factorial"));
        ElfBinary b = ui.get(() -> ui.state.binary.get());
        ui.selectTab("Header");
        String header = ui.tabText("Header");
        assertTrue(header.contains("x86-64") && header.contains("position-independent")
                && header.contains(String.format("0x%x", b.header().entry())), header);
        ui.selectTab("Sections");
        assertTrue(ui.get(() -> UiDriver.all((javafx.scene.Parent) ui.tab("Sections").getContent()).stream()
                .anyMatch(n -> n instanceof javafx.scene.control.TableView<?> t && t.getItems().size() == b.sections().size())));
        long factorial = b.symbolByName("factorial").orElseThrow().address();
        ui.clickFunction("factorial");
        ui.await("factorial shown", () -> !ui.disassembly().getItems().isEmpty()
                && ui.disassembly().getItems().get(0).address() == factorial);
        ui.screenshot(r + "1-open");

        // 3. Breakpoint on factorial, Run; step a few times: the stack grows with each recursion
        ui.clickGutter(factorial);
        assertEquals(factorial, stopAfter(ui.get(() -> ui.button("Run") != null) ? "Run" : "Restart"));
        int depth = ui.get(() -> ui.state.frames.size());
        stopAfter("Step Over");
        for (int i = 0; i < 20 && ui.get(() -> ui.state.frames.size()) <= depth; i++) {
            stopAfter("Step Into");
        }
        assertEquals(depth + 1, (int) ui.get(() -> ui.state.frames.size()));
        stopAfter("Continue");
        assertEquals(depth + 2, (int) ui.get(() -> ui.state.frames.size()));
        ui.screenshot(r + "2-stack");

        // 4. Continue to exit: exit code and program output
        ui.clickGutter(factorial);
        ui.await("breakpoint removed", () -> !ui.controller.hasBreakpointAt(factorial));
        ui.press("Continue");
        ui.awaitSession(SessionState.EXITED);
        assertEquals("Output", ui.selectedTab("Crash"));
        String out = ui.get(() -> ui.state.output.text());
        assertTrue(out.contains("factorial(6) = 720") && out.contains("[Program exited with code 0]"), out);
        assertTrue(ui.statusBar().contains("Program exited with code 0"), ui.statusBar());
        assertTrue(ui.get(() -> ui.state.registers.isEmpty() && ui.state.frames.isEmpty()), "no stale registers after exit");
        ui.screenshot(r + "3-exited");

        // 5. Open crash_null, Run: the Crash tab
        ui.open(Samples.path("crash_null"));
        ui.press("Run");
        ui.await("crash", () -> ui.state.crash.get() != null);
        assertEquals("Crash", ui.selectedTab("Crash"));
        String crash = ui.tabText("Crash");
        assertTrue(crash.contains("SIGSEGV") && crash.contains("crash_null.c:5"), crash);
        ui.screenshot(r + "4-crash");

        // 6. Open infinite_loop (confirm stopping the crashed session), Run, Pause
        ui.open(Samples.path("infinite_loop"));
        ui.press("Run");
        ui.awaitSession(SessionState.RUNNING);
        Thread.sleep(400);
        ui.press("Pause");
        ui.await("paused", () -> ui.state.session.get() == SessionState.STOPPED, 3);
        ui.screenshot(r + "5-paused");

        // 7. Open a text file: friendly error, the previous file stays open
        java.nio.file.Path text = Samples.path("infinite_loop").getParent().getParent().resolve("factorial.c");
        ui.fxLater(() -> ui.window.openChosen(text));
        String confirm = ui.answerDialog(r + "6-confirm", javafx.scene.control.ButtonType.YES);
        assertTrue(confirm.contains("Stop the current debug session?"), confirm);
        String error = ui.answerDialog(r + "7-error", javafx.scene.control.ButtonType.OK);
        assertTrue(error.contains("Cannot open file") && error.contains("Not an ELF file"), error);
        assertEquals("infinite_loop", ui.get(() -> ui.state.binary.get().path().getFileName().toString()));
        ui.await("usable again", () -> !ui.state.loading.get() && ui.state.session.get() == SessionState.IDLE);
        assertTrue(ui.enabled("Run") && ui.enabled("Open"));
    }
}
