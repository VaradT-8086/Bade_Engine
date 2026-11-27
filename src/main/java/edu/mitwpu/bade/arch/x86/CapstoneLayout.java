package edu.mitwpu.bade.arch.x86;

import java.util.Map;
import java.util.Optional;

/**
 * Byte offsets of the {@code cs_insn} fields, per Capstone major version.
 *
 * @param sizeofInsn  sizeof(cs_insn): the stride between instructions in the array cs_disasm returns
 * @param id          offset of {@code unsigned int id}
 * @param address     offset of {@code uint64_t address}
 * @param size        offset of {@code uint16_t size}
 * @param bytes       offset of {@code uint8_t bytes[]}
 * @param mnemonic    offset of {@code char mnemonic[]}
 * @param opStr       offset of {@code char op_str[]}
 * @param bytesLen    length of {@code bytes[]}
 * @param mnemonicLen length of {@code mnemonic[]}
 * @param opStrLen    length of {@code op_str[]}
 */
record CapstoneLayout(int sizeofInsn, int id, int address, int size, int bytes, int mnemonic, int opStr,
                      int bytesLen, int mnemonicLen, int opStrLen) {

    private static final Map<Integer, CapstoneLayout> BY_MAJOR = Map.of(
            // Measured on this machine by scripts/capstone-layout.c: see docs/capstone-layout.txt.
            4, new CapstoneLayout(240, 0, 8, 16, 18, 34, 66, 16, 32, 160),
            // From the Capstone 5 header (bytes[] grew from 16 to 24). Not measured here; the
            // startup self-check in CapstoneDisassembler rejects it if it is wrong.
            5, new CapstoneLayout(248, 0, 8, 16, 18, 42, 74, 24, 32, 160));

    static Optional<CapstoneLayout> forMajor(int major) {
        return Optional.ofNullable(BY_MAJOR.get(major));
    }
}
