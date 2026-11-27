package edu.mitwpu.bade.debug;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Recursive-descent parser for GDB/MI output records. It never throws: a line that is not a
 * well-formed record gives {@link Optional#empty()}, and the caller treats it as program output.
 *
 * <pre>
 * result = variable "=" value
 * value  = const | tuple | list
 * const  = c-string
 * tuple  = "{}" | "{" result ("," result)* "}"
 * list   = "[]" | "[" value ("," value)* "]" | "[" result ("," result)* "]"
 * </pre>
 */
public final class MiParser {
    private static final Logger LOG = Logger.getLogger(MiParser.class.getName());
    private static final Set<String> RESULT_CLASSES = Set.of("done", "running", "connected", "error", "exit");
    private static final int MAX_DEPTH = 200;
    private static final int MAX_TOKEN_DIGITS = 18;

    /** Record starts that may follow program output that had no trailing newline. */
    private static final String[] EMBEDDED_STARTS = {
        "*stopped", "*running", "=thread-group-", "=thread-", "=library-", "=breakpoint-",
        "~\"", "@\"", "&\""
    };
    private static final Pattern EMBEDDED_RESULT = Pattern.compile("\\d+\\^(done|running|connected|error|exit)\\b.*");

    private final String s;
    private int pos;
    private int depth;

    private MiParser(String s) {
        this.s = s;
    }

    /** Parses one line (without its newline). */
    public static Optional<MiRecord> parse(String line) {
        if (line == null) {
            return Optional.empty();
        }
        String l = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
        if (l.trim().equals("(gdb)")) {
            return Optional.of(new MiRecord.Prompt());
        }
        if (l.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(new MiParser(l).record());
        } catch (Malformed | RuntimeException e) {
            LOG.log(Level.FINEST, "not an MI record: " + abbreviate(l), e);
            return Optional.empty();
        }
    }

    /**
     * When a line does not parse because the program printed text without a newline just
     * before a record, returns the index where a valid record starts. Index 0 is never returned.
     */
    public static OptionalInt embeddedRecordStart(String line) {
        if (line == null) {
            return OptionalInt.empty();
        }
        for (int i = 1; i < line.length(); i++) {
            char c = line.charAt(i);
            boolean candidate = false;
            if (c == '*' || c == '=' || c == '~' || c == '@' || c == '&') {
                for (String start : EMBEDDED_STARTS) {
                    if (line.startsWith(start, i)) {
                        candidate = true;
                        break;
                    }
                }
            } else if (Character.isDigit(c) && !Character.isDigit(line.charAt(i - 1))) {
                candidate = EMBEDDED_RESULT.matcher(line).region(i, line.length()).matches();
            }
            if (candidate && parse(line.substring(i)).isPresent()) {
                return OptionalInt.of(i);
            }
        }
        return OptionalInt.empty();
    }

    // ---- grammar ----

    private MiRecord record() throws Malformed {
        OptionalLong token = token();
        if (pos >= s.length()) {
            throw new Malformed("no record type");
        }
        char kind = s.charAt(pos++);
        switch (kind) {
            case '^' -> {
                String cls = word();
                if (!RESULT_CLASSES.contains(cls)) {
                    throw new Malformed("unknown result class " + cls);
                }
                MiValue.Tuple results = trailingResults();
                return new MiRecord.Result(token, cls, results);
            }
            case '*', '+', '=' -> {
                String cls = word();
                if (cls.isEmpty()) {
                    throw new Malformed("empty async class");
                }
                return new MiRecord.Async(token, kind, cls, trailingResults());
            }
            case '~', '@', '&' -> {
                if (token.isPresent()) {
                    throw new Malformed("stream records have no token");
                }
                String text = cString();
                end();
                return new MiRecord.Stream(kind, text);
            }
            default -> throw new Malformed("unknown record type " + kind);
        }
    }

    private OptionalLong token() throws Malformed {
        int start = pos;
        while (pos < s.length() && Character.isDigit(s.charAt(pos))) {
            pos++;
        }
        if (pos == start) {
            return OptionalLong.empty();
        }
        if (pos - start > MAX_TOKEN_DIGITS) {
            throw new Malformed("token too long");
        }
        return OptionalLong.of(Long.parseLong(s.substring(start, pos)));
    }

    /** ("," result)* up to the end of the line. */
    private MiValue.Tuple trailingResults() throws Malformed {
        List<MiValue.Result> results = new ArrayList<>();
        while (pos < s.length()) {
            expect(',');
            results.add(result());
        }
        return results.isEmpty() ? MiValue.Tuple.EMPTY : new MiValue.Tuple(results);
    }

    private MiValue.Result result() throws Malformed {
        String name = variable();
        expect('=');
        return new MiValue.Result(name, value());
    }

    private MiValue value() throws Malformed {
        if (pos >= s.length()) {
            throw new Malformed("missing value");
        }
        char c = s.charAt(pos);
        if (c == '"') {
            return new MiValue.Const(cString());
        }
        if (++depth > MAX_DEPTH) {
            throw new Malformed("nested too deeply");
        }
        try {
            if (c == '{') {
                return tuple();
            }
            if (c == '[') {
                return list();
            }
        } finally {
            depth--;
        }
        throw new Malformed("unexpected '" + c + "'");
    }

    private MiValue.Tuple tuple() throws Malformed {
        expect('{');
        if (peek('}')) {
            pos++;
            return MiValue.Tuple.EMPTY;
        }
        List<MiValue.Result> results = new ArrayList<>();
        do {
            results.add(result());
        } while (consume(','));
        expect('}');
        return new MiValue.Tuple(results);
    }

    private MiValue.MiList list() throws Malformed {
        expect('[');
        if (peek(']')) {
            pos++;
            return MiValue.MiList.EMPTY;
        }
        List<MiValue> values = new ArrayList<>();
        List<MiValue.Result> results = new ArrayList<>();
        do {
            char c = pos < s.length() ? s.charAt(pos) : 0;
            if (c == '"' || c == '{' || c == '[') {
                values.add(value());
            } else {
                MiValue.Result r = result();
                results.add(r);
                values.add(r.value());
            }
        } while (consume(','));
        expect(']');
        if (!results.isEmpty() && results.size() != values.size()) {
            throw new Malformed("list mixes values and results");
        }
        return new MiValue.MiList(values, results);
    }

    private String variable() throws Malformed {
        int start = pos;
        while (pos < s.length()) {
            char c = s.charAt(pos);
            if (Character.isLetterOrDigit(c) || c == '_' || c == '-') {
                pos++;
            } else {
                break;
            }
        }
        if (pos == start) {
            throw new Malformed("expected a name at " + pos);
        }
        return s.substring(start, pos);
    }

    private String word() {
        int start = pos;
        while (pos < s.length() && s.charAt(pos) != ',') {
            char c = s.charAt(pos);
            if (!(Character.isLetterOrDigit(c) || c == '_' || c == '-')) {
                break;
            }
            pos++;
        }
        return s.substring(start, pos);
    }

    private String cString() throws Malformed {
        expect('"');
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            if (pos >= s.length()) {
                throw new Malformed("unterminated string");
            }
            char c = s.charAt(pos++);
            if (c == '"') {
                return out.toString(StandardCharsets.UTF_8);
            }
            if (c != '\\') {
                appendUtf8(out, c);
                continue;
            }
            if (pos >= s.length()) {
                throw new Malformed("escape at end of line");
            }
            char e = s.charAt(pos++);
            switch (e) {
                case 'n' -> out.write('\n');
                case 't' -> out.write('\t');
                case 'r' -> out.write('\r');
                case 'a' -> out.write(7);
                case 'b' -> out.write('\b');
                case 'f' -> out.write('\f');
                case 'v' -> out.write(11);
                case 'e' -> out.write(27);
                case '"', '\\', '\'' -> out.write(e);
                default -> {
                    if (e >= '0' && e <= '7') {
                        int v = e - '0';
                        for (int k = 0; k < 2 && pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '7'; k++) {
                            v = v * 8 + (s.charAt(pos++) - '0');
                        }
                        out.write(v & 0xFF);
                    } else {
                        appendUtf8(out, e);   // unknown escape: keep the character
                    }
                }
            }
        }
    }

    private static void appendUtf8(ByteArrayOutputStream out, char c) {
        if (c < 0x80) {
            out.write(c);
        } else {
            out.writeBytes(String.valueOf(c).getBytes(StandardCharsets.UTF_8));
        }
    }

    private void end() throws Malformed {
        if (pos != s.length()) {
            throw new Malformed("trailing text at " + pos);
        }
    }

    private boolean peek(char c) {
        return pos < s.length() && s.charAt(pos) == c;
    }

    private boolean consume(char c) {
        if (peek(c)) {
            pos++;
            return true;
        }
        return false;
    }

    private void expect(char c) throws Malformed {
        if (!consume(c)) {
            throw new Malformed("expected '" + c + "' at " + pos);
        }
    }

    private static String abbreviate(String l) {
        return l.length() > 200 ? l.substring(0, 200) + "..." : l;
    }

    private static final class Malformed extends Exception {
        Malformed(String message) {
            super(message, null, false, false);
        }
    }
}
