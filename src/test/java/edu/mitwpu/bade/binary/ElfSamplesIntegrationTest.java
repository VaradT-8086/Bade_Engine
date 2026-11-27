package edu.mitwpu.bade.binary;

import edu.mitwpu.bade.arch.SourceLocation;
import edu.mitwpu.bade.testutil.ReadelfOracle;
import edu.mitwpu.bade.testutil.Samples;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** Compares the parser with readelf for every compiled sample. */
@Tag("integration")
class ElfSamplesIntegrationTest {
    private final ElfParser parser = new ElfParser(b -> LineResolver.NONE);

    static List<Path> samples() {
        List<Path> all = Samples.all();
        assertTrue(all.size() >= 15, "expected at least 15 samples, found " + all);
        return all;
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("samples")
    void matchesReadelf(Path sample) throws Exception {
        ReadelfOracle oracle = ReadelfOracle.run(sample);
        ElfBinary bin = parser.load(sample);

        // Header
        assertEquals(oracle.type, bin.header().type(), "e_type");
        assertEquals(oracle.machine, bin.header().machine(), "e_machine");
        assertEquals(oracle.entry, bin.header().entry(), "e_entry");

        // Sections: names, addresses, offsets, sizes in header order
        assertEquals(oracle.sections.size(), bin.sections().size(), "section count");
        for (int i = 0; i < oracle.sections.size(); i++) {
            ReadelfOracle.Sec want = oracle.sections.get(i);
            Section got = bin.sections().get(i);
            assertEquals(want.index(), got.index(), "index of " + want.name());
            assertEquals(want.name(), got.name(), "name of section " + want.index());
            assertEquals(want.addr(), got.addr(), "addr of " + want.name());
            assertEquals(want.offset(), got.offset(), "offset of " + want.name());
            assertEquals(want.size(), got.size(), "size of " + want.name());
            assertFalse(got.bad(), want.name() + " should not be bad");
        }

        // Functions: same set of addresses, and the chosen name is one readelf lists there
        boolean rel = bin.header().type() == ElfHeader.ET_REL;
        Map<String, List<String>> want = oracle.functionNamesByKey(rel);
        Map<String, Symbol> got = new HashMap<>();
        for (Symbol f : bin.functions()) {
            String key = (rel ? Integer.toString(f.shndx()) : "0") + ":" + Long.toHexString(f.address());
            assertNull(got.put(key, f), "duplicate function key " + key);
        }
        if (want.isEmpty()) {
            // No function symbols at all (symbols removed): only a synthesized entry function.
            assertEquals(1, bin.functions().size(), "synthesized functions " + bin.functions());
            assertEquals(oracle.entry, bin.functions().get(0).address());
        } else {
            assertEquals(want.keySet(), got.keySet(), "function addresses");
            for (Map.Entry<String, List<String>> e : want.entrySet()) {
                Symbol f = got.get(e.getKey());
                assertTrue(e.getValue().contains(f.name()),
                        "name " + f.name() + " not among " + e.getValue() + " at " + e.getKey());
                for (String alias : f.aliases()) {
                    assertTrue(e.getValue().contains(alias), "alias " + alias);
                }
            }
        }

        // Every function lies in an executable section and resolves to itself.
        for (Symbol f : bin.functions()) {
            Optional<Section> sec = bin.sectionAt(f.address());
            assertTrue(sec.isPresent() && sec.get().isExecutable(), f.name() + " not in code");
            assertEquals(f.name(), bin.resolve(f.address()).function());
            assertTrue(bin.fileOffsetOf(f.address()).isPresent(), "file offset of " + f.name());
        }
    }

    /** PLT stubs in .plt / .plt.sec get the same name@plt objdump gives them (.plt.got is not named). */
    @ParameterizedTest(name = "{0}")
    @MethodSource("samples")
    void pltStubsMatchObjdump(Path sample) throws Exception {
        ElfBinary bin = parser.load(sample);
        Process p = new ProcessBuilder("objdump", "-d", sample.toString()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes());
        p.waitFor();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?m)^([0-9a-f]+) <([^>@]+@plt)>:").matcher(out);
        int checked = 0;
        while (m.find()) {
            long addr = Long.parseLong(m.group(1), 16);
            String section = bin.sectionAt(addr).map(Section::name).orElse("?");
            if (section.equals(".plt.got")) {
                continue;
            }
            Optional<Symbol> s = bin.symbolAt(addr);
            assertEquals(Optional.of(m.group(2)), s.map(Symbol::name), "stub at 0x" + m.group(1));
            assertEquals(s, bin.symbolAt(addr + 4), "inside the stub");
            assertEquals(s, bin.symbolByName(m.group(2)));
            assertFalse(bin.functions().contains(s.get()), "stubs stay out of functions()");
            checked++;
        }
        if (sample.getFileName().toString().equals("factorial")) {
            assertEquals(1, checked, "printf@plt");
        }
    }

    @Test
    void sampleSpecificExpectations() throws Exception {
        ElfBinary hello = parser.load(Samples.path("hello"));
        assertTrue(hello.header().isPie());
        assertTrue(hello.warnings().isEmpty(), hello.warnings().toString());
        assertTrue(hello.symbolByName("main").isPresent());
        assertTrue(hello.symbolByName("helper").isPresent());
        assertTrue(hello.symbolByName("puts").orElseThrow().isUndefined());
        Section bss = hello.sectionByName(".bss").orElseThrow();
        assertEquals(0, hello.sectionBytes(bss).length);
        Section text = hello.sectionByName(".text").orElseThrow();
        assertEquals(text.size(), hello.sectionBytes(text).length);

        assertFalse(parser.load(Samples.path("factorial_nopie")).header().isPie());

        ElfBinary stripped = parser.load(Samples.path("hello_stripped"));
        assertTrue(stripped.warnings().stream().anyMatch(w -> w.contains("No symbol table")));
        assertEquals("_start", stripped.functions().get(0).name());

        ElfBinary lib = parser.load(Samples.path("lib.so"));
        assertFalse(lib.header().isPie());
        assertTrue(lib.warnings().contains("Shared library: cannot be run directly"));
        assertTrue(lib.symbolByName("lib_add").isPresent());

        ElfBinary obj = parser.load(Samples.path("hello.o"));
        assertTrue(obj.warnings().stream().anyMatch(w -> w.startsWith("Relocatable object")));
        Symbol helper = obj.symbolByName("helper").orElseThrow();
        assertEquals(".text", obj.sectionAt(helper.address()).orElseThrow().name());
        assertEquals("helper", obj.symbolAt(helper.address()).orElseThrow().name());

        ElfBinary asm = parser.load(Samples.path("asm_hello"));
        assertEquals(List.of("_start"), asm.functions().stream().map(Symbol::name).toList());
        assertFalse(asm.header().isPie());
    }

    @Test
    void sourceLinesViaAddr2Line() throws Exception {
        ElfBinary hello = new ElfParser().load(Samples.path("hello"));
        Symbol main = hello.symbolByName("main").orElseThrow();
        Optional<SourceLocation> src = hello.resolve(main.address()).source();
        assertTrue(src.isPresent(), "main should have a source line");
        assertTrue(src.get().file().endsWith("hello.c"), src.get().file());
        assertEquals(8, src.get().line());

        // No source for an address outside any section, and none without debug info.
        assertTrue(hello.resolve(0xDEAD0000L).source().isEmpty());
        ElfBinary stripped = new ElfParser().load(Samples.path("hello_stripped"));
        assertTrue(stripped.resolve(stripped.header().entry()).source().isEmpty());
    }

    @Test
    void addr2LineMissingReturnsEmpty() {
        Addr2LineResolver r = new Addr2LineResolver(Samples.path("hello"), "addr2line-not-installed-xyz");
        assertTrue(r.lookup(0x1139).isEmpty());
        assertTrue(r.lookup(0x1140).isEmpty());
    }
}
