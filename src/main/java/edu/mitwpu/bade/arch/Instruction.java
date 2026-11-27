package edu.mitwpu.bade.arch;

import java.util.OptionalLong;

/** One decoded instruction at a static address. */
public record Instruction(long address, byte[] bytes, String mnemonic,
                          String operands, OptionalLong branchTarget) {
    public int size() { return bytes.length; }
}
