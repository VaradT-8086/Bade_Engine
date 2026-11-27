package edu.mitwpu.bade.arch;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

/**
 * Fixed-output disassembler used to build and run the UI before a real backend exists.
 * Emits a neutral, architecture-free pattern of one-byte "nop" entries, a "call", and a final "ret".
 */
public final class StubDisassembler implements Disassembler {
    @Override
    public List<Instruction> disassemble(byte[] code, long baseAddress) {
        List<Instruction> out = new ArrayList<>();
        if (code == null || code.length == 0) {
            return out;
        }
        int i = 0;
        while (i < code.length) {
            long addr = baseAddress + i;
            int remaining = code.length - i;
            if (i == code.length - 1) {
                out.add(new Instruction(addr, new byte[] {code[i]}, "ret", "", OptionalLong.empty()));
                i += 1;
            } else if (i == 1 && remaining >= 5) {
                byte[] b = slice(code, i, 5);
                long target = baseAddress;
                out.add(new Instruction(addr, b, "call", String.format("0x%x", target), OptionalLong.of(target)));
                i += 5;
            } else {
                out.add(new Instruction(addr, new byte[] {code[i]}, "nop", "", OptionalLong.empty()));
                i += 1;
            }
        }
        return out;
    }

    private static byte[] slice(byte[] src, int from, int len) {
        byte[] b = new byte[len];
        System.arraycopy(src, from, b, 0, len);
        return b;
    }

    @Override
    public void close() {
        // nothing to release
    }
}
