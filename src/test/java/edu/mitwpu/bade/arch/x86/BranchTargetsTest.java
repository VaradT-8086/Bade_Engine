package edu.mitwpu.bade.arch.x86;

import org.junit.jupiter.api.Test;

import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.*;

class BranchTargetsTest {
    @Test
    void directBranches() {
        assertEquals(OptionalLong.of(0x1005), BranchTargets.of("call", "0x1005"));
        assertEquals(OptionalLong.of(0x40), BranchTargets.of("jne", "0x40"));
        assertEquals(OptionalLong.of(0x40), BranchTargets.of("jmp", "0x40"));
        assertEquals(OptionalLong.of(0x40), BranchTargets.of("loopne", "0x40"));
        assertEquals(OptionalLong.of(0x40), BranchTargets.of("bnd jmp", "0x40"));
        assertEquals(OptionalLong.of(0xffffffffffffff00L), BranchTargets.of("jmp", "0xffffffffffffff00"));
    }

    @Test
    void notBranchesOrIndirect() {
        assertTrue(BranchTargets.of("call", "rax").isEmpty());
        assertTrue(BranchTargets.of("jmp", "qword ptr [rip + 0x2fe2]").isEmpty());
        assertTrue(BranchTargets.of("mov", "0x10").isEmpty());
        assertTrue(BranchTargets.of("ret", "").isEmpty());
        assertTrue(BranchTargets.of("call", "5").isEmpty(), "spec: exactly a hex immediate");
        assertTrue(BranchTargets.of("jmp", "0x10000000000000000").isEmpty(), "too large");
    }
}
