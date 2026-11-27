package edu.mitwpu.bade.debug;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** MiParser over transcripts recorded from real GDB 15 runs of the samples, plus hand-made edge cases. */
class MiParserTest {

    static List<String> transcript(String name) throws IOException {
        try (InputStream in = MiParserTest.class.getResourceAsStream("/mi/" + name)) {
            assertNotNull(in, "missing resource /mi/" + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        }
    }

    private static MiRecord parse(String line) {
        return MiParser.parse(line).orElseThrow(() -> new AssertionError("did not parse: " + line));
    }

    private static MiRecord.Result result(List<String> lines, long token) {
        for (String l : lines) {
            Optional<MiRecord> r = MiParser.parse(l);
            if (r.isPresent() && r.get() instanceof MiRecord.Result res
                    && res.token().equals(OptionalLong.of(token))) {
                return res;
            }
        }
        throw new AssertionError("no result with token " + token);
    }

    @ParameterizedTest
    @ValueSource(strings = {"factorial-session.txt", "crash-null.txt", "reads-stdin.txt", "args.txt",
            "interrupt-and-kill.txt", "errors.txt"})
    void realTranscriptsParseCompletely(String name) throws IOException {
        int records = 0;
        List<String> programOutput = new ArrayList<>();
        for (String line : transcript(name)) {
            Optional<MiRecord> r = MiParser.parse(line);
            if (r.isPresent()) {
                records++;
            } else {
                programOutput.add(line);
            }
        }
        assertTrue(records > 10, name + ": only " + records + " records");
        // Lines that are not records must be the program's own output, never GDB's.
        for (String l : programOutput) {
            assertFalse(l.startsWith("*") || l.startsWith("=") || l.startsWith("~\"") || l.matches("\\d+\\^.*"),
                    name + ": GDB record not parsed: " + l);
        }
    }

    @Test
    void factorialSessionDetails() throws IOException {
        List<String> t = transcript("factorial-session.txt");
        // Nested tuple inside a result: bkpt={...,thread-groups=["i1"],...}
        MiValue.Tuple bkpt = result(t, 5).results().tuple("bkpt").orElseThrow();
        assertEquals("1", bkpt.string("number").orElseThrow());
        assertEquals(List.of("i1"), bkpt.list("thread-groups").orElseThrow().strings());
        // List of values
        List<String> names = result(t, 7).results().list("register-names").orElseThrow().strings();
        assertEquals("rax", names.get(0));
        assertEquals("rip", names.get(16));
        // List of tuples
        List<MiValue.Tuple> regs = result(t, 8).results().list("register-values").orElseThrow().tuples();
        assertEquals(4, regs.size());
        assertEquals("0x555555555159", regs.get(2).string("value").orElseThrow());
        // List of results (frame=...,frame=...)
        MiValue.MiList stack = result(t, 10).results().list("stack").orElseThrow();
        assertEquals(List.of("frame", "frame"), stack.results().stream().map(MiValue.Result::name).toList());
        assertEquals("main", stack.tuples().get(1).string("func").orElseThrow());
        assertEquals("f30f1efa554889e5534883ec18897dec", result(t, 9).results().list("memory").orElseThrow()
                .tuples().get(0).string("contents").orElseThrow());
        // Console stream with escaped tab and newline
        assertTrue(t.stream().map(MiParser::parse).flatMap(Optional::stream)
                .anyMatch(r -> r instanceof MiRecord.Stream s && s.text().equals("5\t    if (n <= 1) {\n")));
        // Async exec record with a nested frame and an args list of tuples
        MiRecord.Async stop = t.stream().map(MiParser::parse).flatMap(Optional::stream)
                .filter(r -> r instanceof MiRecord.Async a && a.asyncClass().equals("stopped"))
                .map(r -> (MiRecord.Async) r).findFirst().orElseThrow();
        assertEquals('*', stop.kind());
        assertEquals("breakpoint-hit", stop.results().string("reason").orElseThrow());
        MiValue.Tuple frame = stop.results().tuple("frame").orElseThrow();
        assertEquals("6", frame.list("args").orElseThrow().tuples().get(0).string("value").orElseThrow());
    }

    @Test
    void escapedQuotesInErrorsAndConsole() throws IOException {
        List<String> t = transcript("errors.txt");
        assertEquals("Function \"nosuchfunc\" not defined.", result(t, 6).results().string("msg").orElseThrow());
        assertEquals("No line 9999 in file \"hello.c\".", result(t, 7).results().string("msg").orElseThrow());
        assertEquals("error", result(t, 9).resultClass());
        MiRecord r = parse("~\"Using host libthread_db library \\\"/lib/x86_64-linux-gnu/libthread_db.so.1\\\".\\n\"");
        assertEquals("Using host libthread_db library \"/lib/x86_64-linux-gnu/libthread_db.so.1\".\n",
                ((MiRecord.Stream) r).text());
    }

    @Test
    void handMadeEdgeCases() throws IOException {
        List<String> g = transcript("garbage.txt");
        assertInstanceOf(MiRecord.Prompt.class, parse(g.get(0)));
        assertInstanceOf(MiRecord.Prompt.class, parse(g.get(1)));
        assertTrue(MiParser.parse("hello world").isEmpty());
        assertTrue(MiParser.parse("").isEmpty());
        assertTrue(MiParser.parse("x=5 is not a record").isEmpty());

        assertEquals("tab\there, quote \"q\", backslash \\\\, newline\n",
                ((MiRecord.Stream) parse(g.get(7))).text());
        assertEquals("octal é is e-acute, A is A, cr\r", ((MiRecord.Stream) parse(g.get(8))).text());
        assertEquals('@', ((MiRecord.Stream) parse("@\"target output\\n\"")).kind());
        assertEquals('&', ((MiRecord.Stream) parse("&\"log text\\n\"")).kind());

        MiRecord.Result done = (MiRecord.Result) parse("42^done");
        assertEquals(OptionalLong.of(42), done.token());
        assertTrue(done.results().results().isEmpty());
        assertTrue(((MiRecord.Result) parse("^done")).token().isEmpty());
        for (String cls : List.of("running", "connected", "exit")) {
            assertEquals(cls, ((MiRecord.Result) parse("1^" + cls)).resultClass());
        }

        MiValue.Tuple nested = ((MiRecord.Result) parse(
                "44^done,empty={},list=[],nested={a={b={c=\"d\"}},l=[{x=\"1\"},{x=\"2\"}]}")).results();
        assertTrue(nested.tuple("empty").orElseThrow().results().isEmpty());
        assertTrue(nested.list("list").orElseThrow().values().isEmpty());
        MiValue.Tuple n = nested.tuple("nested").orElseThrow();
        assertEquals("d", n.tuple("a").flatMap(a -> a.tuple("b")).flatMap(b -> b.string("c")).orElseThrow());
        assertEquals(2, n.list("l").orElseThrow().tuples().size());
        assertEquals(List.of("rax", "rbx", ""), ((MiRecord.Result) parse("46^done,names=[\"rax\",\"rbx\",\"\"]"))
                .results().list("names").orElseThrow().strings());

        MiRecord.Async exit = (MiRecord.Async) parse("=thread-group-exited,id=\"i1\",exit-code=\"02\"");
        assertEquals('=', exit.kind());
        assertEquals("02", exit.results().string("exit-code").orElseThrow());

        for (String bad : List.of("51^done,a=", "52^done,a=\"unterminated", "53^done,a={b=\"c\"",
                "54^done,a=[1,2]", "55^bogus", "*stopped,reason=\"x\"trailing", "99999999999999999999999^done",
                "~\"bad escape at end\\", "^done,\"no-name\"", "+download,{section=\".text\"}", "17~\"tok\"")) {
            assertTrue(MiParser.parse(bad).isEmpty(), "should not parse: " + bad);
        }
    }

    @Test
    void recordAfterProgramOutputWithoutNewline() throws IOException {
        String line = transcript("garbage.txt").get(5);
        assertTrue(MiParser.parse(line).isEmpty());
        OptionalInt at = MiParser.embeddedRecordStart(line);
        assertEquals(OptionalInt.of("Enter a number: ".length()), at);
        MiRecord.Async stop = (MiRecord.Async) parse(line.substring(at.getAsInt()));
        assertEquals("stopped", stop.asyncClass());

        String console = transcript("garbage.txt").get(6);
        assertEquals(OptionalInt.of("partial line".length()), MiParser.embeddedRecordStart(console));
        assertEquals(OptionalInt.of(3), MiParser.embeddedRecordStart("abc12^done,value=\"1\""));
        assertTrue(MiParser.embeddedRecordStart("x=5 is not a record").isEmpty());
        assertTrue(MiParser.embeddedRecordStart("total=12 items*3").isEmpty());
    }

    @Test
    void deepNestingAndRandomInputNeverThrow() {
        assertTrue(MiParser.parse("1^done,a=" + "[".repeat(100_000)).isEmpty());
        assertTrue(MiParser.parse("1^done,a=" + "{b=".repeat(10_000)).isEmpty());
        Random rnd = new Random(7);
        String alphabet = "^*=+~@&\"\\{}[],=abc019 ";
        for (int i = 0; i < 20_000; i++) {
            StringBuilder sb = new StringBuilder();
            int len = rnd.nextInt(40);
            for (int k = 0; k < len; k++) {
                sb.append(alphabet.charAt(rnd.nextInt(alphabet.length())));
            }
            MiParser.parse(sb.toString());
            MiParser.embeddedRecordStart(sb.toString());
        }
    }
}
