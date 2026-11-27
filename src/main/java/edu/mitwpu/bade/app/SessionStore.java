package edu.mitwpu.bade.app;

import edu.mitwpu.bade.arch.SourceLocation;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Saves and loads debugging sessions (FR8) as JSON in {@code ~/.bade/sessions}. The JSON is
 * written and parsed by hand. Saving writes a temporary file and then moves it into place.
 */
public final class SessionStore {
    public static final int VERSION = 1;

    /**
     * One saved breakpoint: the static address, plus the source line when known (used when the
     * binary has changed), or a location string for breakpoints GDB resolved itself.
     */
    public record SavedBreakpoint(OptionalLong address, Optional<SourceLocation> source, Optional<String> location) {}

    public record Saved(Path binary, String sha256, List<SavedBreakpoint> breakpoints, List<Long> bookmarks,
                        OptionalLong lastAddress) {
        public Saved {
            breakpoints = List.copyOf(breakpoints);
            bookmarks = List.copyOf(bookmarks);
        }
    }

    /** The session file is not valid; it is left untouched. */
    public static final class SessionFormatException extends Exception {
        public SessionFormatException(String message) {
            super(message);
        }
    }

    private final Path dir;

    public SessionStore(Path dir) {
        this.dir = dir;
    }

    public static SessionStore defaultStore() {
        return new SessionStore(Path.of(System.getProperty("user.home"), ".bade", "sessions"));
    }

    public Path directory() {
        return dir;
    }

    /** {@code <binary-name>-<first 12 hex digits of SHA-256>.json} */
    public Path fileFor(Path binary, String sha256) {
        String name = binary.getFileName() == null ? "binary" : binary.getFileName().toString();
        name = name.replaceAll("[^A-Za-z0-9._-]", "_");
        return dir.resolve(name + "-" + sha256.substring(0, Math.min(12, sha256.length())) + ".json");
    }

    public Path save(Saved s) throws IOException {
        Files.createDirectories(dir);
        Path target = fileFor(s.binary(), s.sha256());
        Path tmp = Files.createTempFile(dir, ".session-", ".tmp");
        try {
            Files.writeString(tmp, toJson(s), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
        return target;
    }

    public Saved load(Path file) throws IOException, SessionFormatException {
        if (Files.size(file) > 16L * 1024 * 1024) {
            throw new SessionFormatException("Session file is too large: " + file);
        }
        String text = Files.readString(file, StandardCharsets.UTF_8);
        try {
            return fromJson(text);
        } catch (SessionFormatException e) {
            throw new SessionFormatException("The session file " + file + " is corrupt: " + e.getMessage());
        }
    }

    public static String sha256(Path file) throws IOException {
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(md.digest());
    }

    // ------------------------------------------------------------------ JSON writing

    static String toJson(Saved s) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"version\": ").append(VERSION).append(",\n");
        sb.append("  \"binary\": ").append(quote(s.binary().toString())).append(",\n");
        sb.append("  \"sha256\": ").append(quote(s.sha256())).append(",\n");
        sb.append("  \"breakpoints\": [");
        for (int i = 0; i < s.breakpoints().size(); i++) {
            SavedBreakpoint bp = s.breakpoints().get(i);
            sb.append(i == 0 ? "\n" : ",\n").append("    {");
            List<String> fields = new ArrayList<>();
            bp.source().ifPresent(src -> {
                fields.add("\"file\": " + quote(src.file()));
                fields.add("\"line\": " + src.line());
            });
            bp.address().ifPresent(a -> fields.add("\"address\": " + quote(Hex.addr(a))));
            bp.location().ifPresent(l -> fields.add("\"location\": " + quote(l)));
            sb.append(String.join(", ", fields)).append('}');
        }
        sb.append(s.breakpoints().isEmpty() ? "],\n" : "\n  ],\n");
        sb.append("  \"bookmarks\": [");
        for (int i = 0; i < s.bookmarks().size(); i++) {
            sb.append(i == 0 ? "" : ", ").append(quote(Hex.addr(s.bookmarks().get(i))));
        }
        sb.append("]");
        s.lastAddress().ifPresent(a -> sb.append(",\n  \"lastAddress\": ").append(quote(Hex.addr(a))));
        sb.append("\n}\n");
        return sb.toString();
    }

    static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    // ------------------------------------------------------------------ JSON reading

    static Saved fromJson(String text) throws SessionFormatException {
        Object root = new JsonReader(text).document();
        Map<?, ?> o = asObject(root, "top level");
        Object version = o.get("version");
        if (!(version instanceof Long v) || v != VERSION) {
            throw new SessionFormatException("unsupported version " + version);
        }
        Path binary;
        try {
            binary = Path.of(string(o, "binary"));
        } catch (RuntimeException e) {
            throw new SessionFormatException("invalid binary path");
        }
        String sha = string(o, "sha256");
        if (!sha.matches("[0-9a-f]{64}")) {
            throw new SessionFormatException("invalid sha256");
        }
        List<SavedBreakpoint> bps = new ArrayList<>();
        for (Object item : list(o, "breakpoints")) {
            Map<?, ?> b = asObject(item, "breakpoint");
            OptionalLong addr = b.containsKey("address") ? OptionalLong.of(address(b.get("address"))) : OptionalLong.empty();
            Optional<SourceLocation> src = Optional.empty();
            if (b.containsKey("file")) {
                Object line = b.get("line");
                if (!(line instanceof Long l) || l < 1 || l > Integer.MAX_VALUE) {
                    throw new SessionFormatException("invalid line number");
                }
                src = Optional.of(new SourceLocation(string(b, "file"), (int) (long) l));
            }
            Optional<String> loc = b.containsKey("location") ? Optional.of(string(b, "location")) : Optional.empty();
            if (addr.isEmpty() && src.isEmpty() && loc.isEmpty()) {
                throw new SessionFormatException("breakpoint without a location");
            }
            bps.add(new SavedBreakpoint(addr, src, loc));
        }
        List<Long> marks = new ArrayList<>();
        if (o.containsKey("bookmarks")) {
            for (Object item : list(o, "bookmarks")) {
                marks.add(address(item));
            }
        }
        OptionalLong last = o.containsKey("lastAddress") ? OptionalLong.of(address(o.get("lastAddress"))) : OptionalLong.empty();
        return new Saved(binary, sha, bps, marks, last);
    }

    private static Map<?, ?> asObject(Object v, String what) throws SessionFormatException {
        if (v instanceof Map<?, ?> m) {
            return m;
        }
        throw new SessionFormatException(what + " is not an object");
    }

    private static String string(Map<?, ?> o, String key) throws SessionFormatException {
        if (o.get(key) instanceof String s) {
            return s;
        }
        throw new SessionFormatException("missing or invalid \"" + key + "\"");
    }

    private static List<?> list(Map<?, ?> o, String key) throws SessionFormatException {
        if (o.get(key) instanceof List<?> l) {
            return l;
        }
        throw new SessionFormatException("missing or invalid \"" + key + "\"");
    }

    private static long address(Object v) throws SessionFormatException {
        if (v instanceof String s) {
            OptionalLong a = Hex.parse(s);
            if (a.isPresent() && s.startsWith("0x")) {
                return a.getAsLong();
            }
        }
        throw new SessionFormatException("invalid address " + v);
    }

    /** Minimal JSON parser: objects, arrays, strings, integers, true, false, null. */
    private static final class JsonReader {
        private static final int MAX_DEPTH = 32;
        private final String s;
        private int pos;

        JsonReader(String s) {
            this.s = s;
        }

        Object document() throws SessionFormatException {
            Object v = value(0);
            skipWs();
            if (pos != s.length()) {
                throw error("unexpected text after the end");
            }
            return v;
        }

        private Object value(int depth) throws SessionFormatException {
            if (depth > MAX_DEPTH) {
                throw error("nested too deeply");
            }
            skipWs();
            if (pos >= s.length()) {
                throw error("unexpected end of file");
            }
            char c = s.charAt(pos);
            if (c == '{') {
                return object(depth);
            }
            if (c == '[') {
                return array(depth);
            }
            if (c == '"') {
                return string();
            }
            if (c == '-' || Character.isDigit(c)) {
                return number();
            }
            if (s.startsWith("true", pos)) {
                pos += 4;
                return Boolean.TRUE;
            }
            if (s.startsWith("false", pos)) {
                pos += 5;
                return Boolean.FALSE;
            }
            if (s.startsWith("null", pos)) {
                pos += 4;
                return null;
            }
            throw error("unexpected character '" + c + "'");
        }

        private Map<String, Object> object(int depth) throws SessionFormatException {
            Map<String, Object> m = new LinkedHashMap<>();
            pos++;
            skipWs();
            if (peek() == '}') {
                pos++;
                return m;
            }
            while (true) {
                skipWs();
                if (peek() != '"') {
                    throw error("expected a key");
                }
                String k = string();
                skipWs();
                expect(':');
                m.put(k, value(depth + 1));
                skipWs();
                char c = next();
                if (c == '}') {
                    return m;
                }
                if (c != ',') {
                    throw error("expected ',' or '}'");
                }
            }
        }

        private List<Object> array(int depth) throws SessionFormatException {
            List<Object> l = new ArrayList<>();
            pos++;
            skipWs();
            if (peek() == ']') {
                pos++;
                return l;
            }
            while (true) {
                l.add(value(depth + 1));
                skipWs();
                char c = next();
                if (c == ']') {
                    return l;
                }
                if (c != ',') {
                    throw error("expected ',' or ']'");
                }
            }
        }

        private String string() throws SessionFormatException {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (true) {
                char c = next();
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    char e = next();
                    switch (e) {
                        case '"', '\\', '/' -> sb.append(e);
                        case 'n' -> sb.append('\n');
                        case 't' -> sb.append('\t');
                        case 'r' -> sb.append('\r');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'u' -> {
                            if (pos + 4 > s.length()) {
                                throw error("bad \\u escape");
                            }
                            try {
                                sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                            } catch (NumberFormatException ex) {
                                throw error("bad \\u escape");
                            }
                            pos += 4;
                        }
                        default -> throw error("bad escape \\" + e);
                    }
                } else if (c < 0x20) {
                    throw error("control character in string");
                } else {
                    sb.append(c);
                }
            }
        }

        private Long number() throws SessionFormatException {
            int start = pos;
            if (peek() == '-') {
                pos++;
            }
            while (pos < s.length() && Character.isDigit(s.charAt(pos))) {
                pos++;
            }
            if (pos < s.length() && ".eE".indexOf(s.charAt(pos)) >= 0) {
                throw error("only whole numbers are expected");
            }
            try {
                return Long.parseLong(s.substring(start, pos));
            } catch (NumberFormatException e) {
                throw error("invalid number");
            }
        }

        private void skipWs() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) {
                pos++;
            }
        }

        private char peek() throws SessionFormatException {
            if (pos >= s.length()) {
                throw error("unexpected end of file");
            }
            return s.charAt(pos);
        }

        private char next() throws SessionFormatException {
            char c = peek();
            pos++;
            return c;
        }

        private void expect(char c) throws SessionFormatException {
            if (next() != c) {
                throw error("expected '" + c + "'");
            }
        }

        private SessionFormatException error(String what) {
            return new SessionFormatException(what + " at character " + pos);
        }
    }
}
