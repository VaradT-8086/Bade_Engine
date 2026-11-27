package edu.mitwpu.bade.arch.x86;

import edu.mitwpu.bade.arch.ArchBackend;
import edu.mitwpu.bade.arch.Disassembler;
import edu.mitwpu.bade.arch.DisassemblerUnavailableException;
import edu.mitwpu.bade.arch.StubDisassembler;

import java.util.List;

/** The x86-64 backend. */
public final class X86_64Backend implements ArchBackend {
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

    @Override
    public Disassembler newDisassembler() throws DisassemblerUnavailableException {
        // TODO(Phase 4): return a CapstoneDisassembler (with ObjdumpDisassembler fallback).
        return new StubDisassembler();
    }
}
