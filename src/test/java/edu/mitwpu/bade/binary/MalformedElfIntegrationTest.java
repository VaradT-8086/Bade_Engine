package edu.mitwpu.bade.binary;

import edu.mitwpu.bade.testutil.Samples;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Corrupted copies of samples/build/hello. Each must give InvalidBinaryException or a warning,
 * never any other exception type. The files are created here, in a temporary directory.
 */
@Tag("integration")
class MalformedElfIntegrationTest {
    @TempDir Path tmp;
    private final ElfParser parser = new ElfParser(b -> LineResolver.NONE);

    private static byte[] hello() throws Exception {
        return Files.readAllBytes(Samples.path("hello"));
    }

    private static ByteBuffer le(byte[] b) {
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
    }

    /** Offset of the section header for the named section, found by reading hello's own headers. */
    private static long sectionHeader(byte[] elf, String name) {
        ByteBuffer bb = le(elf);
        long shoff = bb.getLong(0x28);
        int shnum = bb.getShort(0x3C) & 0xFFFF;
        int shstrndx = bb.getShort(0x3E) & 0xFFFF;
        long strOff = bb.getLong((int) (shoff + shstrndx * 64L + 0x18));
        for (int i = 0; i < shnum; i++) {
            long h = shoff + i * 64L;
            int n = bb.getInt((int) h);
            int start = (int) (strOff + n);
            int end = start;
            while (elf[end] != 0) {
                end++;
            }
            if (new String(elf, start, end - start).equals(name)) {
                return h;
            }
        }
        throw new AssertionError("no section " + name);
    }

    private Map<String, byte[]> variants() throws Exception {
        byte[] h = hello();
        Map<String, byte[]> m = new LinkedHashMap<>();
        m.put("cut-10", Arrays.copyOf(h, 10));
        m.put("cut-100", Arrays.copyOf(h, 100));
        byte[] magic = h.clone();
        magic[1] = 'X';
        m.put("wrong-magic", magic);
        byte[] shoff = h.clone();
        le(shoff).putLong(0x28, h.length + 4096L);
        m.put("shoff-past-eof", shoff);
        byte[] strndx = h.clone();
        le(strndx).putShort(0x3E, (short) 0x7FFF);
        m.put("shstrndx-out-of-range", strndx);
        byte[] huge = h.clone();
        le(huge).putLong((int) (sectionHeader(h, ".text") + 0x20), 0xFFFFFFFFFFFFFFFFL);
        m.put("text-size-ffff", huge);
        return m;
    }

    @Test
    void everyVariantFailsCleanlyOrWarns() throws Exception {
        for (Map.Entry<String, byte[]> e : variants().entrySet()) {
            Path p = tmp.resolve(e.getKey());
            Files.write(p, e.getValue());
            try {
                ElfBinary b = parser.load(p);
                assertFalse(b.warnings().isEmpty(), e.getKey() + " loaded without any warning");
                exercise(b);
            } catch (InvalidBinaryException ok) {
                assertNotNull(ok.getMessage(), e.getKey());
            }
        }
    }

    @Test
    void specificOutcomes() throws Exception {
        Map<String, byte[]> v = variants();
        assertEquals("Not an ELF file (too small)", fail(v.get("cut-10")));
        assertTrue(fail(v.get("cut-100")).startsWith("Truncated or corrupt ELF"));
        assertEquals("Not an ELF file", fail(v.get("wrong-magic")));

        ElfBinary noSh = load(v.get("shoff-past-eof"));
        assertTrue(noSh.warnings().stream().anyMatch(w -> w.contains("outside the file")));
        assertTrue(noSh.sections().stream().allMatch(Section::isPseudo));
        assertEquals(noSh.header().entry(), noSh.functions().get(0).address());
        assertTrue(noSh.sectionBytes(noSh.sectionAt(noSh.header().entry()).orElseThrow()).length > 0);

        ElfBinary badNames = load(v.get("shstrndx-out-of-range"));
        assertTrue(badNames.warnings().stream().anyMatch(w -> w.contains("Section name table index")));
        assertTrue(badNames.symbolByName("main").isPresent(), "symbols still load");

        ElfBinary hugeText = load(v.get("text-size-ffff"));
        assertTrue(hugeText.warnings().stream().anyMatch(w -> w.startsWith("Section .text")));
    }

    /** Flips random bytes in hello (fixed seed); load() may only throw InvalidBinaryException. */
    @Test
    void fuzzSingleByteFlips() throws Exception {
        byte[] h = hello();
        ByteBuffer bb = le(h);
        long phoff = bb.getLong(0x20);
        int phnum = bb.getShort(0x38) & 0xFFFF;
        long shoff = bb.getLong(0x28);
        int shnum = bb.getShort(0x3C) & 0xFFFF;
        Random rnd = new Random(0xBADE);
        Path p = tmp.resolve("fuzz");
        for (int iter = 0; iter < 1000; iter++) {
            byte[] mutated = h.clone();
            int pos = switch (iter % 4) {
                case 0 -> rnd.nextInt(64);                                   // ELF header
                case 1 -> (int) (phoff + rnd.nextInt(Math.max(1, phnum * 56))); // program headers
                case 2 -> (int) (shoff + rnd.nextInt(Math.max(1, shnum * 64))); // section headers
                default -> rnd.nextInt(h.length);                            // anywhere
            };
            mutated[pos] ^= (byte) (1 + rnd.nextInt(255));
            fuzzOne(p, mutated, "iteration " + iter + ", byte 0x" + Integer.toHexString(pos));
        }
    }

    /** Heavier corruption: 16 random bytes at once, 200 times. */
    @Test
    void fuzzMultiByte() throws Exception {
        byte[] h = hello();
        Random rnd = new Random(0x5EED);
        Path p = tmp.resolve("fuzz-multi");
        for (int iter = 0; iter < 200; iter++) {
            byte[] mutated = h.clone();
            for (int k = 0; k < 16; k++) {
                mutated[rnd.nextInt(h.length)] = (byte) rnd.nextInt(256);
            }
            fuzzOne(p, mutated, "multi iteration " + iter);
        }
    }

    private void fuzzOne(Path p, byte[] data, String label) throws Exception {
        Files.write(p, data);
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            try {
                exercise(parser.load(p));
            } catch (InvalidBinaryException expected) {
                // fine
            } catch (Throwable t) {
                throw new AssertionError(label + ": unexpected " + t, t);
            }
        }, label + " took longer than 2 s");
    }

    /** Calls every query, as the UI would. */
    private static void exercise(ElfBinary b) {
        for (Section s : b.sections()) {
            b.sectionBytes(s);
            b.sectionAt(s.addr());
        }
        long entry = b.header().entry();
        b.resolve(entry);
        b.symbolAt(entry);
        b.fileOffsetOf(entry);
        for (Symbol f : b.functions()) {
            b.resolve(f.address());
            b.resolve(f.address() + f.size() - 1);
            b.symbolByName(f.name());
        }
        b.resolve(-1L);
        b.resolve(0);
    }

    private String fail(byte[] data) throws Exception {
        Path p = Files.write(tmp.resolve("x"), data);
        return assertThrows(InvalidBinaryException.class, () -> parser.load(p)).getMessage();
    }

    private ElfBinary load(byte[] data) throws Exception {
        Path p = Files.write(tmp.resolve("y"), data);
        return parser.load(p);
    }
}
