package edu.mitwpu.bade.binary;

import edu.mitwpu.bade.arch.ArchRegistry;
import edu.mitwpu.bade.arch.ResolvedAddress;
import edu.mitwpu.bade.arch.UnsupportedArchException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.function.Predicate;

import static edu.mitwpu.bade.binary.ElfBuilder.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/** Unit tests for every edge case in BUILD_WORKFLOW 3.2, on synthetic ELF files. */
class ElfParserTest {
    @TempDir Path tmp;
    private final ElfParser parser = new ElfParser(b -> LineResolver.NONE);
    private int fileCounter;

    private Path write(byte[] data) throws IOException {
        Path p = tmp.resolve("f" + (fileCounter++));
        Files.write(p, data);
        return p;
    }

    private ElfBinary load(byte[] data) throws Exception {
        return parser.load(write(data));
    }

    private String failMessage(byte[] data) throws IOException {
        Path p = write(data);
        return assertThrows(InvalidBinaryException.class, () -> parser.load(p)).getMessage();
    }

    private static boolean hasWarning(ElfBinary b, String fragment) {
        return b.warnings().stream().anyMatch(w -> w.contains(fragment));
    }

    private static Section section(ElfBinary b, String name) {
        return b.sectionByName(name).orElseThrow(() -> new AssertionError("no section " + name));
    }

    private static List<String> functionNames(ElfBinary b) {
        return b.functions().stream().map(Symbol::name).toList();
    }

    // ---- Normal file ----

    @Test
    void loadsTypicalExecutable() throws Exception {
        ElfBuilder eb = typical();
        ElfBinary b = load(eb.build());
        ElfHeader h = b.header();
        assertEquals(ElfHeader.ET_EXEC, h.type());
        assertEquals(62, h.machine());
        assertEquals(0x401000, h.entry());
        assertFalse(h.isPie());
        assertEquals(List.of(".text", ".data", ".bss", ".symtab", ".strtab", ".shstrtab"),
                b.sections().stream().map(Section::name).toList());
        assertEquals(List.of("main", "helper"), functionNames(b));
        assertEquals(0x40, b.sectionBytes(section(b, ".text")).length);
        assertEquals(eb.fileOffset.get(".text") + 4, b.fileOffsetOf(0x401004).getAsLong());
        assertEquals("helper", b.symbolAt(0x401015).orElseThrow().name());
        assertTrue(b.symbolAt(0x401025).isEmpty(), "past the end of helper");
        ResolvedAddress r = b.resolve(0x401012);
        assertEquals(".text", r.section());
        assertEquals("helper", r.function());
        assertEquals(2, r.offsetInFunction());
        assertEquals(eb.fileOffset.get(".text") + 0x12, r.fileOffset());
        assertTrue(b.warnings().isEmpty(), b.warnings().toString());
    }

    // ---- File-level failures ----

    @Test
    void missingFileDirectoryAndUnreadable() throws Exception {
        Path missing = tmp.resolve("does-not-exist");
        String m1 = assertThrows(InvalidBinaryException.class, () -> parser.load(missing)).getMessage();
        assertTrue(m1.startsWith("Cannot read " + missing + ": "), m1);

        String m2 = assertThrows(InvalidBinaryException.class, () -> parser.load(tmp)).getMessage();
        assertTrue(m2.startsWith("Cannot read " + tmp + ": "), m2);
        assertTrue(m2.contains("directory"), m2);

        Path locked = write(typical().build());
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("---------"));
        assumeFalse(Files.isReadable(locked), "running as root: permissions are not enforced");
        String m3 = assertThrows(InvalidBinaryException.class, () -> parser.load(locked)).getMessage();
        assertEquals("Cannot read " + locked + ": permission denied", m3);
    }

    @Test
    void emptyAndShortFiles() throws Exception {
        assertEquals("Not an ELF file (too small)", failMessage(new byte[0]));
        assertEquals("Not an ELF file (too small)", failMessage(new byte[63]));
    }

    @Test
    void wrongMagic() throws Exception {
        byte[] text = new byte[200];
        byte[] shell = "#!/bin/sh\necho hello\n".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(shell, 0, text, 0, shell.length);
        assertEquals("Not an ELF file", failMessage(text));

        byte[] pe = new byte[200];
        pe[0] = 'M';
        pe[1] = 'Z';
        assertEquals("This is a Windows PE file; only Linux ELF is supported", failMessage(pe));
    }

    @Test
    void elf32IsRejected() throws Exception {
        byte[] b = typical().build();
        b[4] = 1;
        assertEquals("32-bit ELF is not supported; rebuild with -m64", failMessage(b));
    }

    @Test
    void bigEndianIsRejected() throws Exception {
        byte[] b = typical().build();
        b[5] = 2;
        assertEquals("Big-endian ELF is not supported", failMessage(b));
    }

    @Test
    void coreDumpIsRejected() throws Exception {
        ElfBuilder eb = typical();
        eb.eType = ElfHeader.ET_CORE;
        assertEquals("Core dumps are not supported", failMessage(eb.build()));
    }

    @Test
    void hugeFileIsRejected() throws Exception {
        Path big = tmp.resolve("big");
        try (RandomAccessFile f = new RandomAccessFile(big.toFile(), "rw")) {
            f.setLength(3L * 1024 * 1024 * 1024);   // sparse: takes no disk space
        }
        String m = assertThrows(InvalidBinaryException.class, () -> parser.load(big)).getMessage();
        assertTrue(m.startsWith("File too large"), m);
    }

    // ---- File types ----

    @Test
    void otherMachineLoadsButHasNoBackend() throws Exception {
        ElfBuilder eb = typical();
        eb.machine = 183;
        ElfBinary b = load(eb.build());
        assertEquals(183, b.header().machine());
        assertEquals(List.of("main", "helper"), functionNames(b));
        UnsupportedArchException e = assertThrows(UnsupportedArchException.class,
                () -> ArchRegistry.forMachine(b.header().machine()));
        assertTrue(e.getMessage().contains("AArch64"), e.getMessage());
    }

    @Test
    void relocatableObjectUsesSectionRelativeAddresses() throws Exception {
        ElfBuilder eb = new ElfBuilder();
        eb.eType = ElfHeader.ET_REL;
        eb.entry = 0;
        eb.section(".text", Section.SHT_PROGBITS, AX, 0, fill(0x20, 0x90));
        eb.section(".data", Section.SHT_PROGBITS, WA, 0, new byte[8]);
        eb.section(".text.other", Section.SHT_PROGBITS, AX, 0, fill(0x10, 0x90));
        eb.sym("helper", 0, 0x10, GLOBAL, STT_FUNC, ".text");
        eb.sym("main", 0x10, 0x10, GLOBAL, STT_FUNC, ".text");
        eb.sym("other", 0, 0x10, GLOBAL, STT_FUNC, ".text.other");
        ElfBinary b = load(eb.build());

        assertTrue(hasWarning(b, "Relocatable object: addresses are section-relative and it cannot be run"),
                b.warnings().toString());
        // Address 0 is inside .text (the fix for addr == 0), and .text wins over .data.
        assertEquals(".text", b.sectionAt(0).orElseThrow().name());
        assertEquals(".text", b.sectionAt(0x14).orElseThrow().name());
        assertEquals("helper", b.symbolAt(0).orElseThrow().name());
        assertEquals("main", b.symbolAt(0x14).orElseThrow().name());
        assertEquals(eb.fileOffset.get(".text") + 4, b.fileOffsetOf(4).getAsLong());
        // A function at offset 0 of another section is not merged with helper.
        assertEquals(List.of("helper", "other", "main"), functionNames(b));
        assertTrue(b.functions().get(0).aliases().isEmpty());
        assertEquals(".text", b.resolve(0x14).section());
        assertEquals("main", b.resolve(0x14).function());
    }

    @Test
    void sharedLibraryWithoutInterpreter() throws Exception {
        ElfBuilder eb = typical();
        eb.eType = ElfHeader.ET_DYN;
        ElfBinary b = load(eb.build());
        assertFalse(b.header().isPie());
        assertTrue(hasWarning(b, "Shared library: cannot be run directly"));
    }

    @Test
    void pieHasInterpreter() throws Exception {
        ElfBuilder eb = typical();
        eb.eType = ElfHeader.ET_DYN;
        eb.section(".interp", Section.SHT_PROGBITS, Section.SHF_ALLOC, 0x400318,
                "/lib64/ld-linux-x86-64.so.2\0".getBytes(StandardCharsets.US_ASCII));
        eb.segs.add(0, new Seg(Segment.PT_INTERP, 4, ".interp"));
        ElfBinary b = load(eb.build());
        assertTrue(b.header().isPie());
        assertFalse(hasWarning(b, "Shared library"));
    }

    // ---- Section headers ----

    @Test
    void noSectionHeadersFallsBackToSegments() throws Exception {
        ElfBuilder eb = typical();
        eb.sectionHeaders = false;
        ElfBinary b = load(eb.build());
        assertTrue(hasWarning(b, "No section headers"), b.warnings().toString());
        assertEquals(1, b.sections().size());
        Section load0 = b.sections().get(0);
        assertTrue(load0.isPseudo());
        assertTrue(load0.isExecutable());
        assertEquals(load0, b.sectionAt(0x401000).orElseThrow());
        assertEquals(0x40, b.sectionBytes(load0).length);
        assertEquals(List.of("_start"), functionNames(b));
        assertEquals(0x401000, b.functions().get(0).address());
        assertEquals(0x40, b.functions().get(0).size());
    }

    @Test
    void noSectionHeadersAndNoSegmentsIsAnError() throws Exception {
        ElfBuilder eb = typical();
        eb.sectionHeaders = false;
        eb.segs.clear();
        assertTrue(failMessage(eb.build()).startsWith("Truncated or corrupt ELF"));
    }

    @Test
    void sectionHeaderTableOutsideFile() throws Exception {
        byte[] b = typical().build();
        put64(b, 0x28, b.length + 0x1000L);
        ElfBinary bin = load(b);
        assertTrue(hasWarning(bin, "outside the file"), bin.warnings().toString());
        assertTrue(bin.sections().get(0).isPseudo());
    }

    @Test
    void extendedSectionNumbering() throws Exception {
        ElfBuilder eb = typical();
        byte[] b = eb.build();
        int count = eb.index.size();
        put16(b, 0x3C, 0);                       // e_shnum = 0
        put16(b, 0x3E, 0xFFFF);                  // e_shstrndx = SHN_XINDEX
        put64(b, eb.shoff + 0x20, count);        // section 0 sh_size = real count
        put32(b, eb.shoff + 0x28, eb.shstrndx);  // section 0 sh_link = real shstrndx
        ElfBinary bin = load(b);
        assertEquals(List.of(".text", ".data", ".bss", ".symtab", ".strtab", ".shstrtab"),
                bin.sections().stream().map(Section::name).toList());
        assertEquals(List.of("main", "helper"), functionNames(bin));
    }

    @Test
    void wrongSectionHeaderSizeIsAnError() throws Exception {
        byte[] b = typical().build();
        put16(b, 0x3A, 40);
        assertTrue(failMessage(b).contains("section header size 40"));
    }

    @Test
    void sectionPastEndOfFileIsMarkedBad() throws Exception {
        ElfBuilder eb = typical();
        byte[] b = eb.build();
        put64(b, eb.shdr(".data") + 0x18, 0x7FFF0000L);          // offset past EOF
        put64(b, eb.shdr(".text") + 0x20, 0xFFFFFFFFFFFFFFFFL);  // size overflows
        ElfBinary bin = load(b);
        Section data = section(bin, ".data");
        Section text = section(bin, ".text");
        assertTrue(data.bad());
        assertTrue(text.bad());
        assertEquals(0, bin.sectionBytes(data).length);
        assertEquals(0, bin.sectionBytes(text).length);
        assertTrue(hasWarning(bin, "Section .data"));
        assertTrue(hasWarning(bin, "Section .text"));
        // Bad sections are not used for address lookups, and resolve still works.
        assertTrue(bin.sectionAt(0x401000).isEmpty());
        assertEquals("?", bin.resolve(0x401000).section());
    }

    @Test
    void nobitsSectionNeverReadsFileBytes() throws Exception {
        ElfBuilder eb = typical();
        byte[] b = eb.build();
        put64(b, eb.shdr(".bss") + 0x18, 0x7FFFFFFFFFFFL);   // offset nonsense: ignored for NOBITS
        ElfBinary bin = load(b);
        Section bss = section(bin, ".bss");
        assertFalse(bss.bad());
        assertEquals(0, bin.sectionBytes(bss).length);
        assertFalse(hasWarning(bin, ".bss"));
        assertEquals(".bss", bin.sectionAt(0x403010).orElseThrow().name());
        assertTrue(bin.fileOffsetOf(0x403010).isEmpty());
    }

    @Test
    void badSectionNameIndex() throws Exception {
        ElfBuilder eb = typical();
        byte[] b = eb.build();
        put32(b, eb.shdr(".data"), 0xFFFFFF);
        ElfBinary bin = load(b);
        assertTrue(bin.sections().stream().anyMatch(s -> s.name().equals("<bad-name@0xffffff>")));
        assertTrue(hasWarning(bin, "section name(s) could not be read"));
    }

    @Test
    void sectionNameWithoutNulTerminator() throws Exception {
        ElfBuilder eb = typical();
        byte[] b = eb.build();
        // ".shstrtab" is the last string in the table; cutting one byte removes its NUL.
        long sizeField = eb.shdr(".shstrtab") + 0x20;
        long size = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).getLong((int) sizeField);
        put64(b, sizeField, size - 1);
        ElfBinary bin = load(b);
        Predicate<Section> isBad = s -> s.name().startsWith("<bad-name@0x");
        assertEquals(1, bin.sections().stream().filter(isBad).count());
        assertEquals(".text", bin.sections().get(0).name());
        assertTrue(hasWarning(bin, "section name(s) could not be read"));
    }

    @Test
    void sectionNameTableIndexOutOfRange() throws Exception {
        byte[] b = typical().build();
        put16(b, 0x3E, 200);
        ElfBinary bin = load(b);
        assertTrue(hasWarning(bin, "Section name table index 200"));
        assertTrue(bin.sections().stream().allMatch(s -> s.name().startsWith("<bad-name@0x")));
        assertEquals(List.of("main", "helper"), functionNames(bin));
    }

    @Test
    void truncatedProgramHeaderTable() throws Exception {
        byte[] b = typical().build();
        put64(b, 0x20, b.length - 10L);
        ElfBinary bin = load(b);
        assertTrue(hasWarning(bin, "Program header table"));
        assertEquals(List.of("main", "helper"), functionNames(bin));
    }

    // ---- Symbols ----

    @Test
    void noSymtabUsesDynsymAndSynthesizesStart() throws Exception {
        ElfBuilder eb = typical();
        eb.syms.clear();
        eb.sym("puts", 0, 0, GLOBAL, STT_FUNC, null);
        eb.dynamicSymbolsOnly = true;
        ElfBinary bin = load(eb.build());
        assertTrue(hasWarning(bin, "No symbol table (.symtab)"), bin.warnings().toString());
        assertEquals(List.of("_start"), functionNames(bin));
        assertEquals(0x401000, bin.functions().get(0).address());
        assertTrue(bin.symbolByName("puts").orElseThrow().isUndefined());
    }

    @Test
    void noSymtabUsesDefinedDynsymFunctions() throws Exception {
        ElfBuilder eb = typical();
        eb.dynamicSymbolsOnly = true;
        ElfBinary bin = load(eb.build());
        assertEquals(List.of("main", "helper"), functionNames(bin));
        assertTrue(hasWarning(bin, "No symbol table (.symtab)"));
    }

    @Test
    void zeroSizeSymbolsExtendToNextFunctionOrSectionEnd() throws Exception {
        ElfBuilder eb = typical();
        eb.syms.clear();
        eb.sym("a", 0x401000, 0, GLOBAL, STT_FUNC, ".text");
        eb.sym("b", 0x401010, 0, GLOBAL, STT_FUNC, ".text");
        ElfBinary bin = load(eb.build());
        assertEquals(0x10, bin.functions().get(0).size());
        assertEquals(0x30, bin.functions().get(1).size());   // capped at the end of .text (0x401040)
        assertEquals("b", bin.symbolAt(0x40103F).orElseThrow().name());
        assertTrue(bin.symbolAt(0x401040).isEmpty());
    }

    @Test
    void duplicateSymbolsKeepOneWithAliases() throws Exception {
        ElfBuilder eb = typical();
        eb.syms.clear();
        eb.sym("local_main", 0x401000, 0x10, LOCAL, STT_FUNC, ".text");
        eb.sym("weak_main", 0x401000, 0x10, WEAK, STT_FUNC, ".text");
        eb.sym("_main", 0x401000, 0x10, GLOBAL, STT_FUNC, ".text");
        eb.sym("main_entry_point", 0x401000, 0x10, GLOBAL, STT_FUNC, ".text");
        eb.sym("m", 0x401000, 0, GLOBAL, STT_FUNC, ".text");
        // second address: WEAK beats LOCAL
        eb.sym("h_local", 0x401010, 0x10, LOCAL, STT_FUNC, ".text");
        eb.sym("h_weak", 0x401010, 0x10, WEAK, STT_FUNC, ".text");
        ElfBinary bin = load(eb.build());
        assertEquals(List.of("main_entry_point", "h_weak"), functionNames(bin));
        Symbol main = bin.functions().get(0);
        assertEquals(java.util.Set.of("_main", "m", "weak_main", "local_main"), java.util.Set.copyOf(main.aliases()));
        assertEquals(4, main.aliases().size());
        assertEquals(main, bin.symbolByName("weak_main").orElseThrow());
        assertEquals(main, bin.symbolByName("local_main").orElseThrow());
    }

    @Test
    void importsAreNotFunctionsButCanBeLookedUp() throws Exception {
        ElfBinary bin = load(typical().build());
        assertFalse(functionNames(bin).contains("puts"));
        Symbol puts = bin.symbolByName("puts").orElseThrow();
        assertTrue(puts.isUndefined());
        assertEquals("main", bin.symbolByName("main").orElseThrow().name());
        assertTrue(bin.symbolByName("nope").isEmpty());
    }

    @Test
    void badSymbolNameIndex() throws Exception {
        ElfBuilder eb = typical();
        byte[] b = eb.build();
        put32(b, eb.fileOffset.get(".symtab") + 24, 0xABCDEF);   // first real symbol's st_name
        ElfBinary bin = load(b);
        assertTrue(functionNames(bin).contains("<bad-name@0xabcdef>"));
        assertTrue(hasWarning(bin, "symbol name(s) in .symtab could not be read"));
    }

    // ---- Address queries ----

    @Test
    void addressInNoSectionResolvesToUnknown() throws Exception {
        ElfBinary bin = load(typical().build());
        ResolvedAddress r = bin.resolve(0xDEAD0000L);
        assertEquals("?", r.section());
        assertEquals("?", r.function());
        assertEquals(-1, r.fileOffset());
        assertTrue(r.source().isEmpty());
        assertTrue(bin.sectionAt(0xDEAD0000L).isEmpty());
        assertTrue(bin.symbolAt(0xDEAD0000L).isEmpty());
        assertTrue(bin.fileOffsetOf(0xDEAD0000L).isEmpty());
        assertEquals("?", bin.resolve(-1L).section());
        assertEquals("?", bin.resolve(0).function());
    }

    @Test
    void sectionContainsAddressZeroOnlyWhenAllocated() {
        Section text = new Section(1, ".text", Section.SHT_PROGBITS, AX, 0, 0x40, 0x20, 0, 0, 1, 0, false);
        Section debug = new Section(2, ".debug_info", Section.SHT_PROGBITS, 0, 0, 0x60, 0x20, 0, 0, 1, 0, false);
        assertTrue(text.contains(0));
        assertTrue(text.contains(0x1F));
        assertFalse(text.contains(0x20));
        assertFalse(debug.contains(0), "non-allocated sections have no address range");
    }
}
