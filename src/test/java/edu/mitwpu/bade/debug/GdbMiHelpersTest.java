package edu.mitwpu.bade.debug;

import org.junit.jupiter.api.Test;

import edu.mitwpu.bade.arch.x86.X86_64Backend;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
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
    void execArgumentsRedirectStdin() {
        assertEquals("< /dev/null", GdbMiDebugger.execArguments(List.of(), Optional.empty()));
        assertEquals("'a b' < /dev/null", GdbMiDebugger.execArguments(List.of("a b"), Optional.empty()));
        assertEquals("'x' < '/tmp/in put'\\''s.txt'",
                GdbMiDebugger.execArguments(List.of("x"), Optional.of(Path.of("/tmp/in put's.txt"))));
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
    void outermostFrameErrorIsRecognised() {
        assertTrue(GdbMiDebugger.isOutermostFrameError("\"finish\" not meaningful in the outermost frame."));
        assertFalse(GdbMiDebugger.isOutermostFrameError("The program is not being run."));
        assertFalse(GdbMiDebugger.isOutermostFrameError(null));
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

    @Test
    void runningRecordsEmitOneRunningEventPerResume() {
        EventRecorder events = new EventRecorder();
        GdbMiDebugger d = new GdbMiDebugger(new X86_64Backend());
        try {
            d.addListener(events);
            d.handleLine("*running,thread-id=\"all\"");
            d.handleLine("*running,thread-id=\"2\"");
            assertEquals(DebugState.RUNNING, d.state());
            d.handleLine("*stopped,reason=\"end-stepping-range\",frame={addr=\"0x1139\"},thread-id=\"1\"");
            events.await(DebugEvent.Stopped.class, Duration.ofSeconds(5));
            d.handleLine("*running,thread-id=\"all\"");
            d.handleLine("*stopped,reason=\"exited-normally\"");
            events.await(DebugEvent.Exited.class, Duration.ofSeconds(5));
            List<Class<?>> kinds = events.events().stream().<Class<?>>map(Object::getClass).toList();
            assertEquals(List.of(DebugEvent.Running.class, DebugEvent.Stopped.class,
                    DebugEvent.Running.class, DebugEvent.Exited.class), kinds);
        } finally {
            d.close();
        }
    }
}
