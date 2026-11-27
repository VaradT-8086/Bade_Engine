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

    @AfterAll
    void stopApp() throws Exception {
        if (ui != null) {
            ui.stop();
        }
        Thread.sleep(500);
        Process p = new ProcessBuilder("pgrep", "-f", "gdb --interpreter").start();
        String left = new String(p.getInputStream().readAllBytes()).trim();
        p.waitFor();
        assertEquals("", left, "a gdb process outlived the app");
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

        ui.press("Stop");
        ui.awaitSession(SessionState.EXITED);
    }
}
