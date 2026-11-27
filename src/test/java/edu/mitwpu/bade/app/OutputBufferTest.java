package edu.mitwpu.bade.app;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OutputBufferTest {
    @Test
    void joinsPartialLines() {
        OutputBuffer b = new OutputBuffer();
        b.append("hel");
        b.append("lo\nwor");
        b.append("ld\n");
        b.append("\n");
        assertEquals(List.of("hello", "world", ""), b.lines());
    }

    @Test
    void handlesCarriageReturns() {
        OutputBuffer b = new OutputBuffer();
        b.append("a\r\nb\rc\n");
        assertEquals(List.of("a", "b", "c"), b.lines());
    }

    @Test
    void appendLineClosesAnOpenLine() {
        OutputBuffer b = new OutputBuffer();
        b.append("prompt> ");
        b.appendLine("[Program exited with code 0]");
        assertEquals(List.of("prompt> ", "[Program exited with code 0]"), b.lines());
    }

    @Test
    void keepsOnlyTheLastTenThousandLines() {
        OutputBuffer b = new OutputBuffer();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 25_000; i++) {
            sb.append("line ").append(i).append('\n');
            if (i % 1000 == 999) {
                b.append(sb.toString());
                sb.setLength(0);
            }
        }
        assertEquals(OutputBuffer.MAX_LINES, b.lines().size());
        assertEquals("line 15000", b.lines().get(0));
        assertEquals("line 24999", b.lines().get(b.lines().size() - 1));
    }

    @Test
    void oneHugeAppendIsCappedToo() {
        OutputBuffer b = new OutputBuffer();
        b.append("x\n".repeat(30_000));
        assertEquals(OutputBuffer.MAX_LINES, b.lines().size());
    }

    @Test
    void wrapsVeryLongLines() {
        OutputBuffer b = new OutputBuffer();
        b.append("y".repeat(OutputBuffer.MAX_LINE_CHARS * 2 + 5));
        assertEquals(3, b.lines().size());
        b.append("z".repeat(10));
        assertTrue(b.lines().stream().allMatch(l -> l.length() <= OutputBuffer.MAX_LINE_CHARS));
    }

    @Test
    void clearResets() {
        OutputBuffer b = new OutputBuffer();
        b.append("open");
        b.clear();
        b.append("new");
        assertEquals(List.of("new"), b.lines());
    }
}
