package edu.mitwpu.bade.testutil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Runs {@code readelf -hSsW} (test oracle only) and parses the parts the tests compare. */
public final class ReadelfOracle {
    public record Sec(int index, String name, long addr, long offset, long size) {}
    public record Sym(String table, long value, String type, String bind, String ndx, String name) {}

    public int type;
    public int machine;
    public long entry;
    public final List<Sec> sections = new ArrayList<>();
    public final List<Sym> symbols = new ArrayList<>();

    private static final Pattern SEC = Pattern.compile(
            "^\\s*\\[\\s*(\\d+)]\\s+(\\S+)\\s+\\S+\\s+([0-9a-f]{16})\\s+([0-9a-f]+)\\s+([0-9a-f]+)\\s");
    private static final Pattern SYM_TABLE = Pattern.compile("^Symbol table '(\\S+)' contains");
    private static final Pattern SYM = Pattern.compile(
            "^\\s*\\d+:\\s+([0-9a-f]+)\\s+(?:\\d+|0x[0-9a-f]+)\\s+(\\S+)\\s+(\\S+)\\s+\\S+\\s+(\\S+)\\s*(.*)$");

    public static ReadelfOracle run(Path file) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder("readelf", "-hSsW", file.toString());
        pb.environment().put("LC_ALL", "C");
        pb.redirectErrorStream(true);
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!p.waitFor(10, TimeUnit.SECONDS) || p.exitValue() != 0) {
            throw new IOException("readelf failed on " + file + ":\n" + out);
        }
        return parse(out);
    }

    static ReadelfOracle parse(String out) {
        ReadelfOracle r = new ReadelfOracle();
        String table = null;
        for (String line : out.split("\n")) {
            String t = line.trim();
            if (t.startsWith("Type:")) {
                String v = t.substring(5).trim();
                r.type = v.startsWith("REL") ? 1 : v.startsWith("EXEC") ? 2 : v.startsWith("DYN") ? 3
                        : v.startsWith("CORE") ? 4 : -1;
            } else if (t.startsWith("Machine:")) {
                String v = t.substring(8).trim();
                r.machine = v.equals("Advanced Micro Devices X86-64") ? 62 : -1;
            } else if (t.startsWith("Entry point address:")) {
                r.entry = Long.parseUnsignedLong(t.substring(20).trim().substring(2), 16);
            }
            Matcher m = SEC.matcher(line);
            if (m.find() && !m.group(1).equals("0")) {
                r.sections.add(new Sec(Integer.parseInt(m.group(1)), m.group(2),
                        Long.parseUnsignedLong(m.group(3), 16), Long.parseUnsignedLong(m.group(4), 16),
                        Long.parseUnsignedLong(m.group(5), 16)));
                continue;
            }
            Matcher tm = SYM_TABLE.matcher(line);
            if (tm.find()) {
                table = tm.group(1);
                continue;
            }
            Matcher sm = SYM.matcher(line);
            if (table != null && sm.find()) {
                r.symbols.add(new Sym(table, Long.parseUnsignedLong(sm.group(1), 16), sm.group(2),
                        sm.group(3), sm.group(4), cleanName(sm.group(5))));
            }
        }
        return r;
    }

    /** "puts@GLIBC_2.2.5 (3)" becomes "puts@GLIBC_2.2.5". */
    private static String cleanName(String raw) {
        return raw.replaceFirst("\\s+\\(\\d+\\)$", "").trim();
    }

    public boolean hasTable(String name) {
        return symbols.stream().anyMatch(s -> s.table().equals(name));
    }

    /** Defined FUNC / IFUNC symbols from .symtab if present, else .dynsym, grouped by "ndx:address". */
    public Map<String, List<String>> functionNamesByKey(boolean relocatable) {
        String table = hasTable(".symtab") ? ".symtab" : ".dynsym";
        Map<String, List<String>> out = new HashMap<>();
        for (Sym s : symbols) {
            if (!s.table().equals(table) || s.ndx().equals("UND")
                    || !(s.type().equals("FUNC") || s.type().equals("IFUNC"))) {
                continue;
            }
            String key = (relocatable ? s.ndx() : "0") + ":" + Long.toHexString(s.value());
            out.computeIfAbsent(key, k -> new ArrayList<>()).add(s.name());
        }
        return out;
    }
}
