package edu.mitwpu.bade;

import edu.mitwpu.bade.arch.ArchBackend;
import edu.mitwpu.bade.arch.ArchRegistry;
import edu.mitwpu.bade.arch.Disassembler;
import edu.mitwpu.bade.arch.StubDisassembler;
import edu.mitwpu.bade.arch.UnsupportedArchException;
import edu.mitwpu.bade.binary.AddressTranslator;
import edu.mitwpu.bade.debug.DebugState;
import edu.mitwpu.bade.debug.DebuggerException;
import edu.mitwpu.bade.debug.StubDebugger;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SkeletonSmokeTest {

    @Test
    void addressTranslatorRoundTrips() {
        AddressTranslator t = new AddressTranslator();
        assertEquals(0x1139, t.toStatic(0x1139));
        t.setLoadBase(0x555555554000L);
        assertEquals(0x555555555139L, t.toRuntime(0x1139));
        assertEquals(0x1139, t.toStatic(t.toRuntime(0x1139)));
    }

    @Test
    void registryRejectsOtherMachinesByName() throws Exception {
        assertEquals(62, ArchRegistry.forMachine(62).elfMachine());
        UnsupportedArchException e = assertThrows(UnsupportedArchException.class,
                () -> ArchRegistry.forMachine(183));
        assertTrue(e.getMessage().contains("AArch64"), e.getMessage());
    }

    @Test
    void stubDebuggerGuardsState() throws Exception {
        ArchBackend backend = ArchRegistry.forMachine(62);
        try (StubDebugger d = new StubDebugger(backend)) {
            assertThrows(DebuggerException.class, d::run);
            assertEquals(DebugState.NOT_STARTED, d.state());
            d.start(Path.of("/bin/true"), List.of());
            d.run();
            assertEquals(DebugState.STOPPED, d.state());
            assertEquals(backend.generalRegisters().size(), d.readRegisters().size());
            d.close();
            d.close();
            assertEquals(DebugState.DEAD, d.state());
        }
    }

    @Test
    void stubDisassemblerHandlesEmptyInput() {
        try (Disassembler d = new StubDisassembler()) {
            assertTrue(d.disassemble(new byte[0], 0x1000).isEmpty());
            assertFalse(d.disassemble(new byte[8], 0x1000).isEmpty());
        }
    }
}
