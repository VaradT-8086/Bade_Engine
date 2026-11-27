package edu.mitwpu.bade.arch.x86;

import edu.mitwpu.bade.arch.Disassembler;
import edu.mitwpu.bade.arch.DisassemblerUnavailableException;
import edu.mitwpu.bade.arch.FallbackDisassembler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** A missing libcapstone, simulated with -Dbade.capstone.lib pointing at a name that does not exist. */
class CapstoneMissingTest {
    private static final String MISSING = "capstone-not-installed-xyz";
    private String old;

    @BeforeEach
    void pointAtMissingLibrary() {
        old = System.getProperty(CapstoneDisassembler.LIBRARY_PROPERTY);
        System.setProperty(CapstoneDisassembler.LIBRARY_PROPERTY, MISSING);
    }

    @AfterEach
    void restore() {
        if (old == null) {
            System.clearProperty(CapstoneDisassembler.LIBRARY_PROPERTY);
        } else {
            System.setProperty(CapstoneDisassembler.LIBRARY_PROPERTY, old);
        }
    }

    @Test
    void missingLibraryGivesInstallHint() {
        DisassemblerUnavailableException e =
                assertThrows(DisassemblerUnavailableException.class, CapstoneDisassembler::open);
        assertEquals("Capstone library not found. Install it with: sudo apt install libcapstone-dev",
                e.getMessage());
        assertInstanceOf(UnsatisfiedLinkError.class, e.getCause());
        // Asking again gives the same answer without retrying the load.
        assertSame(e, assertThrows(DisassemblerUnavailableException.class, CapstoneDisassembler::open));
    }

    @Test
    void backendFallsBackToObjdumpWithTheHint() throws Exception {
        try (Disassembler d = new X86_64Backend().newDisassembler()) {
            FallbackDisassembler f = assertInstanceOf(FallbackDisassembler.class, d);
            assertTrue(f.notice().contains("sudo apt install libcapstone-dev"), f.notice());
        }
    }

    @Test
    void defaultNamesStillWorkAfterAFailedOverride() throws Exception {
        assertThrows(DisassemblerUnavailableException.class, CapstoneDisassembler::open);
        System.clearProperty(CapstoneDisassembler.LIBRARY_PROPERTY);
        try (CapstoneDisassembler d = CapstoneDisassembler.open()) {
            assertEquals("ret", d.disassemble(new byte[] {(byte) 0xC3}, 0).get(0).mnemonic());
        }
    }

    @Test
    void overrideCanNameTheRealLibrary() throws Exception {
        System.setProperty(CapstoneDisassembler.LIBRARY_PROPERTY, "libcapstone.so.4");
        try (CapstoneDisassembler d = CapstoneDisassembler.open()) {
            assertEquals("4", d.version().split("\\.")[0]);
        }
    }
}
