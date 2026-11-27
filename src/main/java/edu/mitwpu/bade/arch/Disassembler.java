package edu.mitwpu.bade.arch;

import java.util.List;

public interface Disassembler extends AutoCloseable {
    /** Never throws on bad bytes: undecodable bytes become ".byte" instructions. */
    List<Instruction> disassemble(byte[] code, long baseAddress);

    @Override void close();
}
