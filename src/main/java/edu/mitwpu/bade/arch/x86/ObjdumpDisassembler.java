package edu.mitwpu.bade.arch.x86;

import edu.mitwpu.bade.arch.FallbackDisassembler;
import edu.mitwpu.bade.arch.Instruction;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Allowed fallback (BUILD_WORKFLOW 4.4 and 6.5): disassembles by running {@code objdump} on the
 * bytes, written to a temporary raw file. Used only when Capstone is unavailable.
 */
public final class ObjdumpDisassembler implements FallbackDisassembler {
    private static final Logger LOG = Logger.getLogger(ObjdumpDisassembler.class.getName());
    private static final long TIMEOUT_SECONDS = 10;
    private static final Pattern LINE = Pattern.compile("^\\s*([0-9a-f]+):\\s+(.+)$");
    private static Boolean available;

    private final String notice;

    public ObjdumpDisassembler(String notice) {
        this.notice = notice;
    }

    @Override
    public String notice() {
        return notice;
    }

    /** True if {@code objdump --version} runs. Checked once. */
    public static synchronized boolean isAvailable() {
        if (available == null) {
            try {
                Process p = new ProcessBuilder("objdump", "--version")
                        .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                available = p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0;
                if (!available) {
                    p.destroyForcibly();
                }
            } catch (IOException e) {
                available = false;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                available = false;
            }
        }
        return available;
    }

    @Override
    public List<Instruction> disassemble(byte[] code, long baseAddress) {
        if (code == null || code.length == 0) {
            return new ArrayList<>();
        }
        TreeMap<Long, String[]> decoded = new TreeMap<>();
        Path tmp = null;
        Path listing = null;
        try {
            tmp = Files.createTempFile("bade-code-", ".bin");
            Files.write(tmp, code);
            String base = "0x" + Long.toHexString(baseAddress);
            String stop = "0x" + Long.toHexString(baseAddress + code.length);
            ProcessBuilder pb = new ProcessBuilder("objdump", "-D", "-z", "-b", "binary", "-m", "i386:x86-64",
                    "-M", "intel", "--no-show-raw-insn", "--adjust-vma=" + base,
                    "--start-address=" + base, "--stop-address=" + stop, tmp.toString());
            pb.environment().put("LC_ALL", "C");
            pb.redirectError(ProcessBuilder.Redirect.DISCARD);
            // Output goes to a file, so a large listing can never block objdump on a full pipe.
            listing = Files.createTempFile("bade-objdump-", ".txt");
            pb.redirectOutput(listing.toFile());
            Process p = pb.start();
            if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                LOG.warning("objdump timed out after " + TIMEOUT_SECONDS + " s; showing raw bytes");
            } else if (p.exitValue() != 0) {
                LOG.warning("objdump exited with " + p.exitValue() + "; showing raw bytes");
            } else {
                parse(Files.readString(listing, StandardCharsets.UTF_8), baseAddress, code.length, decoded);
            }
        } catch (IOException e) {
            LOG.log(Level.WARNING, "objdump could not be run; showing raw bytes", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            delete(tmp);
            delete(listing);
        }
        return assemble(code, baseAddress, decoded);
    }

    private static void delete(Path p) {
        if (p == null) {
            return;
        }
        try {
            Files.deleteIfExists(p);
        } catch (IOException e) {
            LOG.log(Level.FINE, "could not delete " + p, e);
        }
    }

    private static void parse(String out, long base, int length, TreeMap<Long, String[]> decoded) {
        for (String line : out.split("\n")) {
            Matcher m = LINE.matcher(line);
            if (!m.find()) {
                continue;
            }
            long addr;
            try {
                addr = Long.parseUnsignedLong(m.group(1), 16);
            } catch (NumberFormatException e) {
                continue;
            }
            long off = addr - base;
            if (off < 0 || off >= length) {
                continue;
            }
            String text = m.group(2).strip();
            if (text.startsWith("(bad)")) {
                continue;   // becomes a .byte
            }
            int comment = text.indexOf(" #");
            if (comment >= 0) {
                text = text.substring(0, comment).strip();
            }
            text = text.replaceAll("\\s*<[^>]*>$", "");
            String mnemonic;
            String operands;
            int gap = text.indexOf("  ");
            if (gap >= 0) {
                mnemonic = text.substring(0, gap);
                operands = text.substring(gap).strip();
            } else {
                int sp = text.indexOf(' ');
                mnemonic = sp < 0 ? text : text.substring(0, sp);
                operands = sp < 0 ? "" : text.substring(sp + 1).strip();
            }
            decoded.put(off, new String[] {mnemonic, operands.toLowerCase(Locale.ROOT)});
        }
    }

    /** Covers every input byte: decoded instructions where objdump gave one, ".byte" elsewhere. */
    private static List<Instruction> assemble(byte[] code, long base, TreeMap<Long, String[]> decoded) {
        List<Instruction> out = new ArrayList<>();
        int off = 0;
        while (off < code.length) {
            String[] insn = decoded.get((long) off);
            if (insn == null) {
                out.add(new Instruction(base + off, new byte[] {code[off]}, ".byte",
                        String.format("0x%02x", code[off] & 0xFF), OptionalLong.empty()));
                off++;
                continue;
            }
            Long next = decoded.higherKey((long) off);
            int end = next == null ? code.length : (int) Math.min(next, code.length);
            end = Math.min(end, off + 15);
            out.add(new Instruction(base + off, Arrays.copyOfRange(code, off, end), insn[0], insn[1],
                    BranchTargets.of(insn[0], insn[1])));
            off = end;
        }
        return out;
    }

    @Override
    public void close() {
        // nothing to release
    }
}
