package edu.mitwpu.bade.app;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ArgsParserTest {
    @Test
    void splitsLikeAShell() {
        assertEquals(List.of(), ArgsParser.split("   "));
        assertEquals(List.of("a", "b"), ArgsParser.split(" a  b "));
        assertEquals(List.of("two words", "x"), ArgsParser.split("\"two words\" x"));
        assertEquals(List.of("it's"), ArgsParser.split("\"it's\""));
        assertEquals(List.of("say \"hi\""), ArgsParser.split("'say \"hi\"'"));
        assertEquals(List.of("a b"), ArgsParser.split("a\\ b"));
        assertEquals(List.of(""), ArgsParser.split("''"));
        assertEquals(List.of("ab"), ArgsParser.split("a'b'"));
        assertEquals(List.of("q\"q"), ArgsParser.split("\"q\\\"q\""));
    }

    @Test
    void rejectsUnclosedQuotes() {
        assertThrows(IllegalArgumentException.class, () -> ArgsParser.split("'open"));
        assertThrows(IllegalArgumentException.class, () -> ArgsParser.split("\"open"));
    }
}
