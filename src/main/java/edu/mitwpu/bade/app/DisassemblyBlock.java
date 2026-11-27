package edu.mitwpu.bade.app;

import edu.mitwpu.bade.arch.Instruction;

import java.util.List;
import java.util.Optional;

/**
 * Disassembly of one function (or one region without a symbol), in static addresses.
 *
 * @param fromMemory true when the bytes were read from the running process (no symbol, outside
 *                   the file's code); such blocks are not cached
 * @param error      why there are no instructions, if there are none
 */
public record DisassemblyBlock(long start, long end, String title, List<Instruction> instructions,
                               boolean fromMemory, boolean truncated, Optional<String> error) {
    public DisassemblyBlock {
        instructions = List.copyOf(instructions);
    }

    public static DisassemblyBlock error(long address, String message) {
        return new DisassemblyBlock(address, address, "", List.of(), false, false, Optional.of(message));
    }

    public boolean contains(long address) {
        return error.isEmpty() && Long.compareUnsigned(address, start) >= 0 && Long.compareUnsigned(address, end) < 0;
    }
}
