package edu.mitwpu.bade.binary;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds small synthetic 64-bit ELF files for unit tests, so edge cases can be tested
 * without the compiled samples. After {@link #build()}, the layout offsets are available
 * so tests can corrupt individual fields.
 */
final class ElfBuilder {
    record Sec(String name, int type, long flags, long addr, byte[] data, long nobitsSize) {}
    record Sym(String name, long value, long size, int bind, int type, String section) {}
    record Seg(int type, int flags, String section) {}

    static final long AX = Section.SHF_ALLOC | Section.SHF_EXECINSTR;
    static final long WA = Section.SHF_ALLOC | Section.SHF_WRITE;
    static final int STT_FUNC = 2;
    static final int STT_NOTYPE = 0;
    static final int GLOBAL = 1;
    static final int WEAK = 2;
    static final int LOCAL = 0;

    int eType = ElfHeader.ET_EXEC;
    int machine = 62;
    long entry = 0x401000;
    boolean sectionHeaders = true;
    /** Emit the symbols as .dynsym/.dynstr instead of .symtab/.strtab. */
    boolean dynamicSymbolsOnly = false;

    final List<Sec> secs = new ArrayList<>();
    final List<Sym> syms = new ArrayList<>();
    final List<Seg> segs = new ArrayList<>();

    // Layout results
    long shoff;
    long phoff;
    final Map<String, Integer> index = new HashMap<>();
    final Map<String, Long> fileOffset = new HashMap<>();
    int shstrndx;

    /** A typical executable: .text (0x40 bytes), .data, .bss, main + helper, one import, one PT_LOAD. */
    static ElfBuilder typical() {
        ElfBuilder b = new ElfBuilder();
        b.section(".text", Section.SHT_PROGBITS, AX, 0x401000, fill(0x40, 0x90));
        b.section(".data", Section.SHT_PROGBITS, WA, 0x402000, new byte[] {1, 2, 3, 4});
        b.nobits(".bss", WA, 0x403000, 0x100);
        b.sym("main", 0x401000, 0x10, GLOBAL, STT_FUNC, ".text");
        b.sym("helper", 0x401010, 0x10, GLOBAL, STT_FUNC, ".text");
        b.sym("puts", 0, 0, GLOBAL, STT_FUNC, null);
        b.segs.add(new Seg(Segment.PT_LOAD, Segment.PF_X | 4, ".text"));
        return b;
    }

    static byte[] fill(int n, int value) {
        byte[] b = new byte[n];
        java.util.Arrays.fill(b, (byte) value);
        return b;
    }

    ElfBuilder section(String name, int type, long flags, long addr, byte[] data) {
        secs.add(new Sec(name, type, flags, addr, data, 0));
        return this;
    }

    ElfBuilder nobits(String name, long flags, long addr, long size) {
        secs.add(new Sec(name, Section.SHT_NOBITS, flags, addr, new byte[0], size));
        return this;
    }

    ElfBuilder sym(String name, long value, long size, int bind, int type, String section) {
        syms.add(new Sym(name, value, size, bind, type, section));
        return this;
    }

    /** Offset of the section header for the named section. */
    long shdr(String name) {
        return shoff + (long) index.get(name) * 64;
    }

    byte[] build() {
        // Section list: null, user sections, [sym table, string table], .shstrtab
        List<String> names = new ArrayList<>();
        names.add("");
        for (Sec s : secs) {
            names.add(s.name());
        }
        String symName = dynamicSymbolsOnly ? ".dynsym" : ".symtab";
        String strName = dynamicSymbolsOnly ? ".dynstr" : ".strtab";
        boolean haveSyms = !syms.isEmpty();
        if (haveSyms) {
            names.add(symName);
            names.add(strName);
        }
        names.add(".shstrtab");
        for (int i = 0; i < names.size(); i++) {
            index.put(names.get(i), i);
        }
        shstrndx = names.size() - 1;

        // String tables
        ByteArrayOutputStream shstr = new ByteArrayOutputStream();
        int[] nameOff = new int[names.size()];
        for (int i = 0; i < names.size(); i++) {
            if (i == 0) {
                shstr.write(0);
                continue;
            }
            nameOff[i] = shstr.size();
            shstr.writeBytes(names.get(i).getBytes(StandardCharsets.UTF_8));
            shstr.write(0);
        }
        ByteArrayOutputStream str = new ByteArrayOutputStream();
        str.write(0);
        ByteBuffer symtab = le(24 * (syms.size() + 1));
        symtab.position(24);
        for (Sym s : syms) {
            int off = str.size();
            str.writeBytes(s.name().getBytes(StandardCharsets.UTF_8));
            str.write(0);
            int shndx = s.section() == null ? 0 : index.get(s.section());
            symtab.putInt(off).put((byte) ((s.bind() << 4) | s.type())).put((byte) 0)
                    .putShort((short) shndx).putLong(s.value()).putLong(s.size());
        }

        int nSegs = segs.size();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        long cursor = 64 + (long) nSegs * 56;
        phoff = nSegs > 0 ? 64 : 0;
        long[] offs = new long[names.size()];
        long[] sizes = new long[names.size()];
        List<byte[]> contents = new ArrayList<>();
        contents.add(new byte[0]);
        for (Sec s : secs) {
            contents.add(s.data());
        }
        if (haveSyms) {
            contents.add(symtab.array());
            contents.add(str.toByteArray());
        }
        contents.add(shstr.toByteArray());
        for (int i = 1; i < names.size(); i++) {
            cursor = align(cursor, 16);
            offs[i] = cursor;
            byte[] c = contents.get(i);
            sizes[i] = c.length;
            cursor += c.length;
            fileOffset.put(names.get(i), offs[i]);
        }
        shoff = align(cursor, 8);
        long total = shoff + (long) names.size() * 64;

        ByteBuffer out = le((int) total);
        // ELF header
        out.put(new byte[] {0x7F, 'E', 'L', 'F', 2, 1, 1, 0});
        out.putShort(0x10, (short) eType).putShort(0x12, (short) machine).putInt(0x14, 1)
                .putLong(0x18, entry).putLong(0x20, phoff).putLong(0x28, sectionHeaders ? shoff : 0)
                .putShort(0x34, (short) 64).putShort(0x36, (short) 56).putShort(0x38, (short) nSegs)
                .putShort(0x3A, (short) 64).putShort(0x3C, (short) (sectionHeaders ? names.size() : 0))
                .putShort(0x3E, (short) (sectionHeaders ? shstrndx : 0));
        // Program headers
        for (int i = 0; i < nSegs; i++) {
            Seg g = segs.get(i);
            int idx = index.get(g.section());
            Sec s = secs.get(idx - 1);
            long b = 64 + (long) i * 56;
            long fsz = s.type() == Section.SHT_NOBITS ? 0 : sizes[idx];
            long msz = s.type() == Section.SHT_NOBITS ? s.nobitsSize() : sizes[idx];
            out.putInt((int) b, g.type()).putInt((int) b + 4, g.flags()).putLong((int) b + 8, offs[idx])
                    .putLong((int) b + 0x10, s.addr()).putLong((int) b + 0x18, s.addr())
                    .putLong((int) b + 0x20, fsz).putLong((int) b + 0x28, msz).putLong((int) b + 0x30, 0x1000);
        }
        // Section contents
        for (int i = 1; i < names.size(); i++) {
            byte[] c = contents.get(i);
            out.put((int) offs[i], c);
        }
        // Section headers
        for (int i = 1; i < names.size(); i++) {
            long b = shoff + (long) i * 64;
            int type;
            long flags = 0;
            long addr = 0;
            long size = sizes[i];
            int link = 0;
            long entsize = 0;
            if (i <= secs.size()) {
                Sec s = secs.get(i - 1);
                type = s.type();
                flags = s.flags();
                addr = s.addr();
                if (type == Section.SHT_NOBITS) {
                    size = s.nobitsSize();
                }
            } else if (haveSyms && names.get(i).equals(symName)) {
                type = dynamicSymbolsOnly ? Section.SHT_DYNSYM : Section.SHT_SYMTAB;
                link = index.get(strName);
                entsize = 24;
            } else {
                type = Section.SHT_STRTAB;
            }
            out.putInt((int) b, nameOff[i]).putInt((int) b + 4, type).putLong((int) b + 8, flags)
                    .putLong((int) b + 0x10, addr).putLong((int) b + 0x18, offs[i]).putLong((int) b + 0x20, size)
                    .putInt((int) b + 0x28, link).putInt((int) b + 0x2C, 0).putLong((int) b + 0x30, 1)
                    .putLong((int) b + 0x38, entsize);
        }
        return out.array();
    }

    private static long align(long v, long a) {
        return (v + a - 1) / a * a;
    }

    private static ByteBuffer le(int n) {
        return ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN);
    }

    static void put16(byte[] b, long off, int v) {
        ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).putShort((int) off, (short) v);
    }

    static void put32(byte[] b, long off, long v) {
        ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).putInt((int) off, (int) v);
    }

    static void put64(byte[] b, long off, long v) {
        ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).putLong((int) off, v);
    }
}
