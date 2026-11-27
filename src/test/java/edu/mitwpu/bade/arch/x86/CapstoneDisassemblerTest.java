package edu.mitwpu.bade.arch.x86;

import edu.mitwpu.bade.arch.Disassembler;
import edu.mitwpu.bade.arch.Instruction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HexFormat;
import java.util.List;
import java.util.OptionalLong;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class CapstoneDisassemblerTest {
    private CapstoneDisassembler dis;

    @BeforeEach
    void open() throws Exception {
        dis = CapstoneDisassembler.open();
    }

    @AfterEach
    void close() {
        dis.close();
    }

    private static byte[] hex(String s) {
        return HexFormat.of().parseHex(s.replace(" ", ""));
    }

    private Instruction single(String bytes, long address) {
        List<Instruction> out = dis.disassemble(hex(bytes), address);
        assertEquals(1, out.size(), out.toString());
        return out.get(0);
    }

    private static String text(Instruction i) {
        return i.operands().isEmpty() ? i.mnemonic() : i.mnemonic() + " " + i.operands();
    }

    @Test
    void gateCases() {
        assertEquals("push rbp", text(single("55", 0x1000)));
        assertEquals("ret", text(single("c3", 0x1000)));
        assertEquals("mov rbp, rsp", text(single("48 89 e5", 0x1000)));
        assertEquals("ud2", text(single("0f 0b", 0x1000)));

        Instruction call = single("e8 00 00 00 00", 0x1000);
        assertEquals("call 0x1005", text(call));
        assertEquals(OptionalLong.of(0x1005), call.branchTarget());
        assertEquals(5, call.size());

        Instruction indirect = single("ff d0", 0x1000);
        assertEquals("call rax", text(indirect));
        assertTrue(indirect.branchTarget().isEmpty());
    }

    @Test
    void invalidBytesBecomeDataAndTheCallReturns() {
        List<Instruction> out = dis.disassemble(hex("ff ff ff"), 0x2000);
        assertFalse(out.isEmpty());
        assertTrue(out.stream().allMatch(i -> i.mnemonic().equals(".byte")), out.toString());
        assertCovers(out, 3, 0x2000);
    }

    @Test
    void emptyInput() {
        assertTrue(dis.disassemble(new byte[0], 0x1000).isEmpty());
        assertTrue(dis.disassemble(null, 0x1000).isEmpty());
    }

    @Test
    void instructionFieldsAndAddresses() {
        // push rbp; mov rbp, rsp; jmp 0x3000 (rel8 -6); ret
        List<Instruction> out = dis.disassemble(hex("55 48 89 e5 eb fa c3"), 0x3000);
        assertEquals(List.of("push rbp", "mov rbp, rsp", "jmp 0x3000", "ret"),
                out.stream().map(CapstoneDisassemblerTest::text).toList());
        assertEquals(List.of(0x3000L, 0x3001L, 0x3004L, 0x3006L),
                out.stream().map(Instruction::address).toList());
        assertArrayEquals(hex("48 89 e5"), out.get(1).bytes());
        assertEquals(OptionalLong.of(0x3000), out.get(2).branchTarget());
    }

    @Test
    void ripRelativeJumpHasNoTarget() {
        Instruction jmp = single("ff 25 e2 2f 00 00", 0x1000);
        assertEquals("jmp qword ptr [rip + 0x2fe2]", text(jmp));
        assertTrue(jmp.branchTarget().isEmpty());
    }

    @Test
    void conditionalAndLoopTargets() {
        assertEquals(OptionalLong.of(0x1010), single("75 0e", 0x1000).branchTarget());   // jne
        assertEquals(OptionalLong.of(0x1000), single("e2 fe", 0x1000).branchTarget());   // loop
        assertTrue(single("90", 0x1000).branchTarget().isEmpty());
    }

    @Test
    void manualFallbackMakesProgressWithoutSkipData() throws Exception {
        // 06 is invalid in 64-bit mode. With SKIPDATA off Capstone stops at it, so the
        // ".byte" fallback in the loop must step over it and continue decoding.
        try (CapstoneDisassembler raw = CapstoneDisassembler.open(false)) {
            List<Instruction> out = raw.disassemble(hex("06 06 55 c3"), 0x4000);
            assertEquals(List.of(".byte 0x06", ".byte 0x06", "push rbp", "ret"),
                    out.stream().map(CapstoneDisassemblerTest::text).toList());
            assertCovers(out, 4, 0x4000);
        }
        List<Instruction> skip = dis.disassemble(hex("06 06 55 c3"), 0x4000);
        assertEquals(List.of(".byte", ".byte", "push", "ret"),
                skip.stream().map(Instruction::mnemonic).toList());
    }

    @Test
    void randomBytesAlwaysCoverTheWholeInput() throws Exception {
        Random rnd = new Random(42);
        try (CapstoneDisassembler raw = CapstoneDisassembler.open(false)) {
            for (int iter = 0; iter < 300; iter++) {
                byte[] code = new byte[1 + rnd.nextInt(512)];
                rnd.nextBytes(code);
                assertCovers(dis.disassemble(code, 0x400000), code.length, 0x400000);
                assertCovers(raw.disassemble(code, 0x400000), code.length, 0x400000);
            }
        }
    }

    @Test
    void largeInputSpansSeveralBatches() {
        byte[] nops = new byte[CapstoneDisassembler.BATCH * 3 + 7];
        java.util.Arrays.fill(nops, (byte) 0x90);
        List<Instruction> out = dis.disassemble(nops, 0x10000);
        assertEquals(nops.length, out.size());
        assertCovers(out, nops.length, 0x10000);
    }

    @Test
    void openAndClose1000Times() throws Exception {
        for (int i = 0; i < 1000; i++) {
            try (Disassembler d = CapstoneDisassembler.open()) {
                assertEquals("ret", d.disassemble(new byte[] {(byte) 0xC3}, i).get(0).mnemonic());
            }
        }
    }

    @Test
    void closeIsIdempotentAndUseAfterCloseFails() throws Exception {
        CapstoneDisassembler d = CapstoneDisassembler.open();
        d.close();
        d.close();
        assertThrows(IllegalStateException.class, () -> d.disassemble(new byte[] {0x55}, 0));
    }

    @Test
    void reportsLoadedVersionWithKnownLayout() {
        int major = Integer.parseInt(dis.version().split("\\.")[0]);
        assertTrue(CapstoneLayout.forMajor(major).isPresent(), dis.version());
    }

    /** Instructions are contiguous from base and cover exactly {@code length} bytes. */
    static void assertCovers(List<Instruction> out, int length, long base) {
        long expect = base;
        for (Instruction i : out) {
            assertEquals(expect, i.address(), "gap or overlap at " + Long.toHexString(expect));
            assertTrue(i.size() >= 1, "empty instruction");
            expect += i.size();
        }
        assertEquals(base + length, expect, "covered length");
    }
}
