package edu.mitwpu.bade.app;

import edu.mitwpu.bade.arch.ResolvedAddress;
import edu.mitwpu.bade.arch.SourceLocation;
import edu.mitwpu.bade.binary.ElfBinary;
import edu.mitwpu.bade.binary.ElfHeader;
import edu.mitwpu.bade.binary.Section;
import edu.mitwpu.bade.binary.Symbol;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * A tiny in-memory "binary": .text at 0x1000 (0x400 bytes of 0x90), .data at 0x4000, and two
 * functions, helper at 0x1139 and main at 0x1160. Source lines are fake (fake.c, line = offset).
 */
final class FakeElfBinary implements ElfBinary {
    static final long HELPER = 0x1139;
    static final long MAIN = 0x1160;

    private final Path path;
    private final ElfHeader header;
    private final List<Section> sections = List.of(
            new Section(1, ".text", Section.SHT_PROGBITS, Section.SHF_ALLOC | Section.SHF_EXECINSTR,
                    0x1000, 0x1000, 0x400, 0, 0, 16, 0, false),
            new Section(2, ".data", Section.SHT_PROGBITS, Section.SHF_ALLOC | Section.SHF_WRITE,
                    0x4000, 0x3000, 0x100, 0, 0, 8, 0, false));
    private final List<Symbol> functions = List.of(
            new Symbol("helper", HELPER, 0x27, 0x12, 0, 1, List.of()),
            new Symbol("main", MAIN, 0x40, 0x12, 0, 1, List.of()));

    FakeElfBinary(Path path, int type, boolean pie) {
        this(path, type, pie, 62);
    }

    FakeElfBinary(Path path, int type, boolean pie, int machine) {
        this.path = path;
        this.header = new ElfHeader(type, machine, 0x1040, pie, 2, 1);
    }

    static FakeElfBinary pie() {
        return new FakeElfBinary(Path.of("/tmp/fake-pie"), ElfHeader.ET_DYN, true);
    }

    @Override public Path path() { return path; }
    @Override public ElfHeader header() { return header; }
    @Override public List<Section> sections() { return sections; }
    @Override public List<Symbol> functions() { return functions; }
    @Override public List<String> warnings() { return List.of(); }

    @Override
    public byte[] sectionBytes(Section s) {
        byte[] b = new byte[(int) s.size()];
        Arrays.fill(b, (byte) 0x90);
        return b;
    }

    @Override
    public Optional<Section> sectionByName(String name) {
        return sections.stream().filter(s -> s.name().equals(name)).findFirst();
    }

    @Override
    public Optional<Section> sectionAt(long a) {
        return sections.stream().filter(s -> s.contains(a)).findFirst();
    }

    @Override
    public Optional<Symbol> symbolAt(long a) {
        return functions.stream().filter(f -> a >= f.address() && a < f.address() + f.size()).findFirst();
    }

    @Override
    public Optional<Symbol> symbolByName(String name) {
        return functions.stream().filter(f -> f.name().equals(name)).findFirst();
    }

    @Override
    public OptionalLong fileOffsetOf(long a) {
        return sectionAt(a).map(s -> OptionalLong.of(a - s.addr() + s.offset())).orElse(OptionalLong.empty());
    }

    @Override
    public ResolvedAddress resolve(long a) {
        Optional<Symbol> f = symbolAt(a);
        return new ResolvedAddress(a, sectionAt(a).map(Section::name).orElse("?"),
                f.map(Symbol::name).orElse("?"), f.map(s -> a - s.address()).orElse(0L),
                fileOffsetOf(a).orElse(-1),
                f.map(s -> new SourceLocation("fake.c", (int) (a - s.address()) + 1)));
    }
}
