package edu.mitwpu.bade.binary;

import edu.mitwpu.bade.arch.SourceLocation;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class Addr2LineResolverTest {
    @Test
    void parsesOutput() {
        assertEquals(Optional.of(new SourceLocation("/src/hello.c", 8)),
                Addr2LineResolver.parse("main\n/src/hello.c:8\n"));
        assertEquals(Optional.of(new SourceLocation("/src/a.c", 12)),
                Addr2LineResolver.parse("f\n/src/a.c:12 (discriminator 3)\ng\n/src/a.c:30\n"));
        assertTrue(Addr2LineResolver.parse("??\n??:0\n").isEmpty());
        assertTrue(Addr2LineResolver.parse("??\n??:?\n").isEmpty());
        assertTrue(Addr2LineResolver.parse("main\n/src/hello.c:?\n").isEmpty());
        assertTrue(Addr2LineResolver.parse("").isEmpty());
    }
}
