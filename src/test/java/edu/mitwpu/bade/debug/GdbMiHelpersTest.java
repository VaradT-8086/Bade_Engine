package edu.mitwpu.bade.debug;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.OptionalInt;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.*;

class GdbMiHelpersTest {
    @Test
    void quoting() {
        assertEquals("\"/a b/c\\\"d\\\\e\"", GdbMiDebugger.miQuote("/a b/c\"d\\e"));
        assertEquals("'a b' 'q\"x' 'it'\\''s' '$HOME'",
                GdbMiDebugger.shellArguments(List.of("a b", "q\"x", "it's", "$HOME")));
        assertEquals("", GdbMiDebugger.shellArguments(List.of()));
        assertEquals("''", GdbMiDebugger.shellArguments(List.of("")));
    }

    @Test
    void exitCodesAreOctal() {
        assertEquals(OptionalInt.of(2), GdbMiDebugger.parseExitCode("02"));
        assertEquals(OptionalInt.of(255), GdbMiDebugger.parseExitCode("0377"));
        assertEquals(OptionalInt.of(0), GdbMiDebugger.parseExitCode("0"));
        assertTrue(GdbMiDebugger.parseExitCode("").isEmpty());
        assertTrue(GdbMiDebugger.parseExitCode("zz").isEmpty());
    }

    @Test
    void friendlyMessages() {
        assertEquals(GdbMiDebugger.PERMISSION_DENIED,
                GdbMiDebugger.friendly("During startup program exited with code 126."));
        assertEquals(GdbMiDebugger.PTRACE_BLOCKED, GdbMiDebugger.friendly("ptrace: Operation not permitted."));
        assertEquals(GdbMiDebugger.PTRACE_BLOCKED,
                GdbMiDebugger.friendly("Could not trace the inferior process.\nptrace: Operation not permitted."));
        assertEquals("Function \"x\" not defined.", GdbMiDebugger.friendly("Function \"x\" not defined."));
    }

    @Test
    void hexParsing() {
        assertEquals(OptionalLong.of(0x555555555159L), GdbMiDebugger.parseHex("0x0000555555555159"));
        assertEquals(OptionalLong.of(-1L), GdbMiDebugger.parseHex("0xffffffffffffffff"));
        assertTrue(GdbMiDebugger.parseHex("<unavailable>").isEmpty());
        assertTrue(GdbMiDebugger.parseHex("0x").isEmpty());
        assertTrue(GdbMiDebugger.parseHex("0x1ffffffffffffffff").isEmpty());
    }
}
