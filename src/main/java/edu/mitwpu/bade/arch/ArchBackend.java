package edu.mitwpu.bade.arch;

import java.util.List;

/** Everything architecture-specific the rest of the application needs. */
public interface ArchBackend {
    String name();
    int elfMachine();
    List<String> generalRegisters();
    String pcRegister();
    String spRegister();
    Disassembler newDisassembler() throws DisassemblerUnavailableException;
}
