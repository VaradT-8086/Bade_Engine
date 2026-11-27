package edu.mitwpu.bade.arch.x86;

import edu.mitwpu.bade.arch.Disassembler;
import edu.mitwpu.bade.arch.FallbackDisassembler;
import edu.mitwpu.bade.arch.Instruction;
import org.junit.jupiter.api.Test;

import java.util.HexFormat;
import java.util.List;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.*;

class ObjdumpDisassemblerTest {
    private final ObjdumpDisassembler dis = new ObjdumpDisassembler("test");

    @Test
    void decodesSimpleCode() {
        assertTrue(ObjdumpDisassembler.isAvailable(), "objdump is required for tests (binutils)");
        byte[] code = HexFormat.of().parseHex("554889e5e800000000ffd0c3");
        List<Instruction> out = dis.disassemble(code, 0x1000);
        assertEquals(List.of("push", "mov", "call", "call", "ret"),
                out.stream().map(Instruction::mnemonic).toList());
        assertEquals("rbp,rsp", out.get(1).operands());
        assertEquals(OptionalLong.of(0x1009), out.get(2).branchTarget());
        assertTrue(out.get(3).branchTarget().isEmpty());
        CapstoneDisassemblerTest.assertCovers(out, code.length, 0x1000);
    }

    @Test
    void invalidBytesAndEmptyInput() {
        List<Instruction> out = dis.disassemble(new byte[] {6, 6, (byte) 0xC3}, 0x2000);
        CapstoneDisassemblerTest.assertCovers(out, 3, 0x2000);
        assertEquals("ret", out.get(out.size() - 1).mnemonic());
        assertTrue(dis.disassemble(new byte[0], 0).isEmpty());
    }

    @Test
    void backendFallsBackWhenCapstoneIsOff() throws Exception {
        String old = System.getProperty(X86_64Backend.CAPSTONE_PROPERTY);
        System.setProperty(X86_64Backend.CAPSTONE_PROPERTY, "off");
        try (Disassembler d = new X86_64Backend().newDisassembler()) {
            FallbackDisassembler f = assertInstanceOf(FallbackDisassembler.class, d);
            assertTrue(f.notice().startsWith("Using objdump fallback"), f.notice());
        } finally {
            if (old == null) {
                System.clearProperty(X86_64Backend.CAPSTONE_PROPERTY);
            } else {
                System.setProperty(X86_64Backend.CAPSTONE_PROPERTY, old);
            }
        }
        try (Disassembler d = new X86_64Backend().newDisassembler()) {
            assertInstanceOf(CapstoneDisassembler.class, d);
        }
    }
}
