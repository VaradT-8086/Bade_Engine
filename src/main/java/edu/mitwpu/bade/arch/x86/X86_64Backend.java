package edu.mitwpu.bade.arch.x86;

import edu.mitwpu.bade.arch.ArchBackend;
import edu.mitwpu.bade.arch.Disassembler;
import edu.mitwpu.bade.arch.DisassemblerUnavailableException;

import java.util.List;
import java.util.logging.Logger;

/** The x86-64 backend. */
public final class X86_64Backend implements ArchBackend {
    private static final Logger LOG = Logger.getLogger(X86_64Backend.class.getName());
    /** Set {@code -Dbade.capstone=off} to force the objdump fallback (for testing). */
    public static final String CAPSTONE_PROPERTY = "bade.capstone";
    public static final int EM_X86_64 = 62;

    private static final List<String> REGISTERS = List.of(
            "rax", "rbx", "rcx", "rdx", "rsi", "rdi", "rbp", "rsp",
            "r8", "r9", "r10", "r11", "r12", "r13", "r14", "r15",
            "rip", "eflags");

    @Override public String name() { return "x86-64"; }
    @Override public int elfMachine() { return EM_X86_64; }
    @Override public List<String> generalRegisters() { return REGISTERS; }
    @Override public String pcRegister() { return "rip"; }
    @Override public String spRegister() { return "rsp"; }

    /**
     * Returns a Capstone disassembler. If Capstone is unusable and objdump is installed, returns
     * the {@link ObjdumpDisassembler} fallback, whose notice the UI shows in the status bar.
     * Otherwise throws with the Capstone error (which includes the install hint).
     */
    @Override
    public Disassembler newDisassembler() throws DisassemblerUnavailableException {
        DisassemblerUnavailableException failure;
        if ("off".equals(System.getProperty(CAPSTONE_PROPERTY))) {
            failure = new DisassemblerUnavailableException("Capstone disabled (-D" + CAPSTONE_PROPERTY + "=off)");
        } else {
            try {
                return CapstoneDisassembler.open();
            } catch (DisassemblerUnavailableException e) {
                failure = e;
            }
        }
        if (ObjdumpDisassembler.isAvailable()) {
            LOG.warning("Using objdump fallback: " + failure.getMessage());
            return new ObjdumpDisassembler("Using objdump fallback (" + failure.getMessage() + ")");
        }
        throw failure;
    }
}
