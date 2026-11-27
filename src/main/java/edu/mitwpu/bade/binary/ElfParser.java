package edu.mitwpu.bade.binary;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Parses 64-bit little-endian ELF files. Malformed input produces {@link InvalidBinaryException}
 * or a warning, never any other exception.
 */
public final class ElfParser implements BinaryAnalyzer {
    static final long MAX_FILE_SIZE = Integer.MAX_VALUE;
    static final long MAP_THRESHOLD = 64L * 1024 * 1024;
    static final int EHDR_SIZE = 64;
    static final int SHDR_SIZE = 64;
    static final int PHDR_SIZE = 56;
    static final int SYM_SIZE = 24;
    static final int RELA_SIZE = 24;
    static final int SHT_RELA = 4;
    static final int SHN_XINDEX = 0xFFFF;
    static final int SHN_ABS = 0xFFF1;
    static final int MAX_NAME = 4096;
    static final int STB_LOCAL = 0;
    static final int STB_GLOBAL = 1;
    static final int STB_WEAK = 2;

    private final Function<ElfBinary, LineResolver> lineResolverFactory;

    /** Uses {@link LineResolvers#forBinary} for source lines. */
    public ElfParser() {
        this(LineResolvers::forBinary);
    }

    public ElfParser(Function<ElfBinary, LineResolver> lineResolverFactory) {
        this.lineResolverFactory = Objects.requireNonNull(lineResolverFactory);
    }

    @Override
    public ElfBinary load(Path file) throws InvalidBinaryException {
        if (file == null) {
            throw new InvalidBinaryException("No file given");
        }
        ByteSource src = open(file);
        return new Reader(file, src, lineResolverFactory).read();
    }

    private static ByteSource open(Path file) throws InvalidBinaryException {
        BasicFileAttributes attrs;
        try {
            attrs = Files.readAttributes(file, BasicFileAttributes.class);
        } catch (IOException | SecurityException e) {
            throw cannotRead(file, e);
        }
        if (attrs.isDirectory()) {
            throw new InvalidBinaryException("Cannot read " + file + ": it is a directory");
        }
        if (!attrs.isRegularFile()) {
            throw new InvalidBinaryException("Cannot read " + file + ": not a regular file");
        }
        long size = attrs.size();
        if (size > MAX_FILE_SIZE) {
            throw new InvalidBinaryException("File too large: " + file + " is " + size
                    + " bytes; files over 2 GB are not supported");
        }
        if (size < EHDR_SIZE) {
            throw new InvalidBinaryException("Not an ELF file (too small)");
        }
        try {
            if (size > MAP_THRESHOLD) {
                try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
                    ByteBuffer mapped = ch.map(FileChannel.MapMode.READ_ONLY, 0, size);
                    return new ByteSource(mapped, size);
                }
            }
            byte[] data = Files.readAllBytes(file);
            if (data.length < EHDR_SIZE) {
                throw new InvalidBinaryException("Not an ELF file (too small)");
            }
            return new ByteSource(ByteBuffer.wrap(data), data.length);
        } catch (IOException | SecurityException e) {
            throw cannotRead(file, e);
        }
    }

    private static InvalidBinaryException cannotRead(Path file, Exception e) {
        String reason;
        if (e instanceof NoSuchFileException) {
            reason = "file not found";
        } else if (e instanceof AccessDeniedException || e instanceof SecurityException) {
            reason = "permission denied";
        } else {
            reason = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        }
        return new InvalidBinaryException("Cannot read " + file + ": " + reason, e);
    }

    /** State for parsing one file. */
    private static final class Reader {
        private final Path file;
        private final ByteSource src;
        private final Function<ElfBinary, LineResolver> lineResolverFactory;
        private final List<String> warnings = new ArrayList<>();

        Reader(Path file, ByteSource src, Function<ElfBinary, LineResolver> lineResolverFactory) {
            this.file = file;
            this.src = src;
            this.lineResolverFactory = lineResolverFactory;
        }

        ElfBinary read() throws InvalidBinaryException {
            checkIdent();
            int type = src.u16(0x10, "e_type");
            int machine = src.u16(0x12, "e_machine");
            long entry = src.u64(0x18, "e_entry");
            long phoff = src.u64(0x20, "e_phoff");
            long shoff = src.u64(0x28, "e_shoff");
            int phentsize = src.u16(0x36, "e_phentsize");
            int phnum = src.u16(0x38, "e_phnum");
            int shentsize = src.u16(0x3A, "e_shentsize");
            int shnum = src.u16(0x3C, "e_shnum");
            int shstrndx = src.u16(0x3E, "e_shstrndx");

            if (type == ElfHeader.ET_CORE) {
                throw new InvalidBinaryException("Core dumps are not supported");
            }
            if (type != ElfHeader.ET_REL && type != ElfHeader.ET_EXEC && type != ElfHeader.ET_DYN) {
                throw new InvalidBinaryException("Unsupported ELF file type " + type);
            }

            List<Segment> segments = readSegments(phoff, phentsize, phnum);
            boolean hasInterp = segments.stream().anyMatch(s -> s.type() == Segment.PT_INTERP);
            boolean isPie = type == ElfHeader.ET_DYN && hasInterp;
            if (type == ElfHeader.ET_REL) {
                warn("Relocatable object: addresses are section-relative and it cannot be run");
            } else if (type == ElfHeader.ET_DYN && !hasInterp) {
                warn("Shared library: cannot be run directly");
            }

            Section[] raw = readSections(shoff, shentsize, shnum, shstrndx);
            List<Section> sections;
            if (raw == null) {
                sections = pseudoSections(segments);
                if (sections.isEmpty()) {
                    throw new InvalidBinaryException(
                            "Truncated or corrupt ELF: no usable section headers or program segments");
                }
            } else {
                sections = List.of(raw).subList(1, raw.length);
            }

            ElfHeader header = new ElfHeader(type, machine, entry, isPie, 2, 1);
            boolean rel = type == ElfHeader.ET_REL;

            List<Symbol> symtab = List.of();
            List<Symbol> dynsym = List.of();
            if (raw != null) {
                Optional<Section> st = firstOfType(raw, Section.SHT_SYMTAB);
                Optional<Section> ds = firstOfType(raw, Section.SHT_DYNSYM);
                if (st.isPresent()) {
                    symtab = readSymbolTable(raw, st.get());
                }
                if (ds.isPresent()) {
                    dynsym = readSymbolTable(raw, ds.get());
                }
                if (st.isEmpty()) {
                    warn("No symbol table (.symtab): the binary has had its symbols removed, "
                            + "so function names are limited");
                }
            }
            List<Symbol> nameSource = symtab.isEmpty() ? dynsym : symtab;

            List<Symbol> functions = buildFunctions(raw, sections, nameSource, rel, entry);
            List<Symbol> plt = raw == null ? List.of() : pltStubs(raw, dynsym);
            Map<String, Symbol> byName = new java.util.HashMap<>(buildNameIndex(functions, symtab, dynsym));
            for (Symbol p : plt) {
                byName.putIfAbsent(p.name(), p);
            }

            return new ParsedElfBinary(file, src, header, sections, functions, plt, byName,
                    warnings, lineResolverFactory);
        }

        private void warn(String message) {
            warnings.add(message);
        }

        private void checkIdent() throws InvalidBinaryException {
            int b0 = src.u8(0, "e_ident");
            int b1 = src.u8(1, "e_ident");
            int b2 = src.u8(2, "e_ident");
            int b3 = src.u8(3, "e_ident");
            if (b0 != 0x7F || b1 != 'E' || b2 != 'L' || b3 != 'F') {
                if (b0 == 'M' && b1 == 'Z') {
                    throw new InvalidBinaryException(
                            "This is a Windows PE file; only Linux ELF is supported");
                }
                throw new InvalidBinaryException("Not an ELF file");
            }
            int cls = src.u8(4, "EI_CLASS");
            if (cls == 1) {
                throw new InvalidBinaryException("32-bit ELF is not supported; rebuild with -m64");
            }
            if (cls != 2) {
                throw new InvalidBinaryException("Not a valid ELF file: unknown class " + cls);
            }
            int data = src.u8(5, "EI_DATA");
            if (data == 2) {
                throw new InvalidBinaryException("Big-endian ELF is not supported");
            }
            if (data != 1) {
                throw new InvalidBinaryException("Not a valid ELF file: unknown data encoding " + data);
            }
        }

        private List<Segment> readSegments(long phoff, int phentsize, int phnum)
                throws InvalidBinaryException {
            if (phoff == 0 || phnum == 0) {
                return List.of();
            }
            if (phentsize != PHDR_SIZE) {
                warn("Unexpected program header size " + phentsize + " (expected 56); program headers ignored");
                return List.of();
            }
            if (!src.inBounds(phoff, (long) phnum * PHDR_SIZE)) {
                warn(String.format("Program header table at offset 0x%x is outside the file; "
                        + "program headers ignored", phoff));
                return List.of();
            }
            List<Segment> out = new ArrayList<>(phnum);
            for (int i = 0; i < phnum; i++) {
                long b = phoff + (long) i * PHDR_SIZE;
                out.add(new Segment(
                        (int) src.u32(b, "p_type"),
                        (int) src.u32(b + 4, "p_flags"),
                        src.u64(b + 8, "p_offset"),
                        src.u64(b + 0x10, "p_vaddr"),
                        src.u64(b + 0x20, "p_filesz"),
                        src.u64(b + 0x28, "p_memsz"),
                        src.u64(b + 0x30, "p_align")));
            }
            return out;
        }

        /** Returns all section headers (index 0 included), or null when there are none usable. */
        private Section[] readSections(long shoff, int shentsize, int shnum, int shstrndx)
                throws InvalidBinaryException {
            if (shoff == 0) {
                warn("No section headers: using program segments as sections");
                return null;
            }
            if (shentsize != SHDR_SIZE) {
                throw new InvalidBinaryException(
                        "Unsupported section header size " + shentsize + " (expected 64)");
            }
            if (!src.inBounds(shoff, SHDR_SIZE)) {
                warn(String.format("Section header table at offset 0x%x is outside the file: "
                        + "using program segments as sections", shoff));
                return null;
            }
            long count = shnum;
            if (count == 0) {
                count = src.u64(shoff + 0x20, "section 0 sh_size");   // extended numbering
            }
            long strndx = shstrndx;
            if (strndx == SHN_XINDEX) {
                strndx = src.u32(shoff + 0x28, "section 0 sh_link");
            }
            if (count == 0) {
                warn("No section headers: using program segments as sections");
                return null;
            }
            long max = (src.size() - shoff) / SHDR_SIZE;
            if (Long.compareUnsigned(count, max) > 0) {
                warn(String.format("Section header table (%s entries at offset 0x%x) runs past the end "
                        + "of the file: using program segments as sections", Long.toUnsignedString(count), shoff));
                return null;
            }
            int n = (int) count;

            long[] nameIdx = new long[n];
            int[] types = new int[n];
            long[] flags = new long[n];
            long[] addrs = new long[n];
            long[] offs = new long[n];
            long[] sizes = new long[n];
            int[] links = new int[n];
            int[] infos = new int[n];
            long[] aligns = new long[n];
            long[] entsizes = new long[n];
            for (int i = 0; i < n; i++) {
                long b = shoff + (long) i * SHDR_SIZE;
                nameIdx[i] = src.u32(b, "sh_name");
                types[i] = (int) src.u32(b + 4, "sh_type");
                flags[i] = src.u64(b + 8, "sh_flags");
                addrs[i] = src.u64(b + 0x10, "sh_addr");
                offs[i] = src.u64(b + 0x18, "sh_offset");
                sizes[i] = src.u64(b + 0x20, "sh_size");
                links[i] = (int) src.u32(b + 0x28, "sh_link");
                infos[i] = (int) src.u32(b + 0x2C, "sh_info");
                aligns[i] = src.u64(b + 0x30, "sh_addralign");
                entsizes[i] = src.u64(b + 0x38, "sh_entsize");
            }

            boolean strOk = strndx > 0 && strndx < n
                    && types[(int) strndx] != Section.SHT_NOBITS
                    && src.inBounds(offs[(int) strndx], sizes[(int) strndx]);
            if (!strOk) {
                warn("Section name table index " + strndx + " is out of range or unreadable; "
                        + "section names are unavailable");
            }
            long strOff = strOk ? offs[(int) strndx] : 0;
            long strSize = strOk ? sizes[(int) strndx] : 0;

            Section[] out = new Section[n];
            int badNames = 0;
            for (int i = 0; i < n; i++) {
                String name;
                if (i == 0) {
                    name = "";
                } else {
                    Optional<String> s = strOk ? src.cString(strOff, strSize, nameIdx[i], MAX_NAME)
                            : Optional.empty();
                    if (s.isPresent()) {
                        name = s.get();
                    } else {
                        name = String.format("<bad-name@0x%x>", nameIdx[i]);
                        if (strOk) {
                            badNames++;
                        }
                    }
                }
                boolean bad = i > 0 && types[i] != Section.SHT_NOBITS && !src.inBounds(offs[i], sizes[i]);
                if (bad) {
                    warn(String.format("Section %s (offset 0x%x, size 0x%x) lies outside the file; "
                            + "its contents are unavailable", name, offs[i], sizes[i]));
                }
                out[i] = new Section(i, name, types[i], flags[i], addrs[i], offs[i], sizes[i],
                        links[i], infos[i], aligns[i], entsizes[i], bad);
            }
            if (badNames > 0) {
                warn(badNames + " section name(s) could not be read from the section name table");
            }
            return out;
        }

        private List<Section> pseudoSections(List<Segment> segments) {
            List<Section> out = new ArrayList<>();
            int k = 0;
            for (Segment seg : segments) {
                if (seg.type() != Segment.PT_LOAD) {
                    continue;
                }
                long flags = Section.SHF_ALLOC;
                if ((seg.flags() & Segment.PF_X) != 0) {
                    flags |= Section.SHF_EXECINSTR;
                }
                if ((seg.flags() & Segment.PF_W) != 0) {
                    flags |= Section.SHF_WRITE;
                }
                boolean noBits = seg.filesz() == 0;
                long size = noBits ? seg.memsz() : seg.filesz();
                boolean bad = !noBits && !src.inBounds(seg.offset(), seg.filesz());
                String name = "LOAD#" + k;
                if (bad) {
                    warn(String.format("Segment %s (offset 0x%x, size 0x%x) lies outside the file; "
                            + "its contents are unavailable", name, seg.offset(), seg.filesz()));
                }
                out.add(new Section(-1 - k, name, noBits ? Section.SHT_NOBITS : Section.SHT_PROGBITS,
                        flags, seg.vaddr(), seg.offset(), size, 0, 0, seg.align(), 0, bad));
                k++;
            }
            return out;
        }

        /**
         * Names the PLT stubs, as objdump does: entry {@code i} of {@code .rela.plt} belongs to stub
         * {@code i} of {@code .plt.sec} or, without it, stub {@code i + 1} of {@code .plt} (stub 0
         * is the resolver). The stub size is the section size divided by the stub count, so nothing
         * architecture-specific is assumed; layouts that do not divide evenly are left unnamed.
         * Returns {@code name@plt} symbols sorted by address; they are not in {@code functions()}.
         */
        private List<Symbol> pltStubs(Section[] raw, List<Symbol> dynsym) throws InvalidBinaryException {
            Optional<Section> rela = Optional.empty();
            Section plt = null;
            Section pltSec = null;
            for (Section sec : raw) {
                switch (sec.name()) {
                    case ".rela.plt" -> rela = Optional.of(sec);
                    case ".plt" -> plt = sec;
                    case ".plt.sec" -> pltSec = sec;
                    default -> { }
                }
            }
            if (rela.isEmpty() || rela.get().bad() || rela.get().type() != SHT_RELA || dynsym.isEmpty()) {
                return List.of();
            }
            long n = rela.get().size() / RELA_SIZE;
            if (n == 0 || n > 1_000_000) {
                return List.of();
            }
            Section stubs;
            long first;
            if (pltSec != null && !pltSec.bad() && pltSec.size() % n == 0) {
                stubs = pltSec;
                first = 0;
            } else if (plt != null && !plt.bad() && plt.size() % (n + 1) == 0) {
                stubs = plt;
                first = 1;
            } else {
                return List.of();
            }
            long stubSize = stubs.size() / (n + first);
            if (stubSize < 1 || stubSize > 64) {
                return List.of();
            }
            List<Symbol> out = new ArrayList<>();
            for (long i = 0; i < n; i++) {
                long info = src.u64(rela.get().offset() + i * RELA_SIZE + 8, "r_info");
                long symIndex = info >>> 32;
                if (symIndex == 0 || symIndex >= dynsym.size()) {
                    continue;
                }
                String name = dynsym.get((int) symIndex).name();
                if (name.isEmpty() || name.startsWith("<bad-name")) {
                    continue;
                }
                long addr = stubs.addr() + (i + first) * stubSize;
                out.add(new Symbol(name + "@plt", addr, stubSize, STB_GLOBAL << 4 | Symbol.STT_FUNC, 0,
                        stubs.index(), List.of()));
            }
            out.sort(ParsedElfBinary.BY_ADDRESS);
            return out;
        }

        private static Optional<Section> firstOfType(Section[] raw, int type) {
            for (int i = 1; i < raw.length; i++) {
                if (raw[i].type() == type) {
                    return Optional.of(raw[i]);
                }
            }
            return Optional.empty();
        }

        private List<Symbol> readSymbolTable(Section[] raw, Section table) throws InvalidBinaryException {
            if (table.bad()) {
                return List.of();   // already warned
            }
            if (table.entsize() != SYM_SIZE && table.entsize() != 0) {
                warn("Symbol table " + table.name() + " has entry size " + table.entsize()
                        + " (expected 24); symbols ignored");
                return List.of();
            }
            int link = table.link();
            Section strtab = link > 0 && link < raw.length ? raw[link] : null;
            boolean strOk = strtab != null && strtab.type() == Section.SHT_STRTAB && !strtab.bad();
            if (!strOk) {
                warn("Symbol table " + table.name() + " has no usable string table; "
                        + "symbol names are unavailable");
            }
            long count = table.size() / SYM_SIZE;
            List<Symbol> out = new ArrayList<>((int) Math.min(count, 1 << 20));
            int badNames = 0;
            for (long i = 0; i < count; i++) {
                long b = table.offset() + i * SYM_SIZE;
                long nameIdx = src.u32(b, "st_name");
                int info = src.u8(b + 4, "st_info");
                int other = src.u8(b + 5, "st_other");
                int shndx = src.u16(b + 6, "st_shndx");
                long value = src.u64(b + 8, "st_value");
                long size = src.u64(b + 0x10, "st_size");
                String name;
                if (i == 0) {
                    name = "";
                } else {
                    Optional<String> s = strOk
                            ? src.cString(strtab.offset(), strtab.size(), nameIdx, MAX_NAME)
                            : Optional.empty();
                    if (s.isPresent()) {
                        name = s.get();
                    } else {
                        name = String.format("<bad-name@0x%x>", nameIdx);
                        if (strOk) {
                            badNames++;
                        }
                    }
                }
                out.add(new Symbol(name, value, size, info, other, shndx, List.of()));
            }
            if (badNames > 0) {
                warn(badNames + " symbol name(s) in " + table.name() + " could not be read");
            }
            return out;
        }

        private Optional<Section> owner(Section[] raw, List<Section> sections, Symbol s) {
            int idx = s.shndx();
            if (raw != null && idx > 0 && idx < raw.length) {
                return Optional.of(raw[idx]);
            }
            return ParsedElfBinary.findSection(sections, s.address());
        }

        private List<Symbol> buildFunctions(Section[] raw, List<Section> sections, List<Symbol> source,
                                            boolean rel, long entry) {
            // Group by address (and by section for relocatable objects, where every section starts at 0).
            Map<List<Long>, List<Symbol>> groups = new LinkedHashMap<>();
            for (Symbol s : source) {
                if (!s.isFunction() || s.isUndefined()) {
                    continue;
                }
                List<Long> key = List.of(rel ? (long) s.shndx() : 0L, s.address());
                groups.computeIfAbsent(key, k -> new ArrayList<>()).add(s);
            }
            List<Symbol> chosen = new ArrayList<>();
            for (List<Symbol> g : groups.values()) {
                g.sort(PREFERENCE);
                Symbol best = g.get(0);
                Set<String> aliases = new LinkedHashSet<>();
                for (Symbol s : g) {
                    if (!s.name().equals(best.name())) {
                        aliases.add(s.name());
                    }
                }
                chosen.add(new Symbol(best.name(), best.address(), best.size(), best.info(), best.other(),
                        best.shndx(), List.copyOf(aliases)));
            }

            if (chosen.isEmpty() && entry != 0) {
                Optional<Section> sec = ParsedElfBinary.findSection(sections, entry);
                if (sec.isPresent()) {
                    String name = "_start";
                    for (Symbol s : source) {
                        if (s.address() == entry && !s.isUndefined() && !s.name().isEmpty()
                                && !s.name().startsWith("<bad-name")) {
                            name = s.name();
                            break;
                        }
                    }
                    int shndx = sec.get().index() > 0 ? sec.get().index() : SHN_ABS;
                    chosen.add(new Symbol(name, entry, 0, (STB_GLOBAL << 4) | Symbol.STT_FUNC, 0, shndx, List.of()));
                }
            }

            // Size 0: distance to the next function in the same section, capped at the section end.
            Map<Integer, List<Integer>> bySection = new HashMap<>();
            List<Optional<Section>> owners = new ArrayList<>(chosen.size());
            for (int i = 0; i < chosen.size(); i++) {
                Optional<Section> o = owner(raw, sections, chosen.get(i));
                owners.add(o);
                int key = o.map(Section::index).orElse(Integer.MIN_VALUE);
                bySection.computeIfAbsent(key, k -> new ArrayList<>()).add(i);
            }
            for (List<Integer> idxs : bySection.values()) {
                idxs.sort((a, b) -> Long.compareUnsigned(chosen.get(a).address(), chosen.get(b).address()));
                for (int j = 0; j < idxs.size(); j++) {
                    int i = idxs.get(j);
                    Symbol s = chosen.get(i);
                    if (s.size() != 0) {
                        continue;
                    }
                    long end = 0;
                    boolean haveEnd = false;
                    Optional<Section> o = owners.get(i);
                    if (o.isPresent() && o.get().contains(s.address())) {
                        end = o.get().addr() + o.get().size();
                        haveEnd = true;
                    }
                    for (int k = j + 1; k < idxs.size(); k++) {
                        long next = chosen.get(idxs.get(k)).address();
                        if (Long.compareUnsigned(next, s.address()) > 0) {
                            if (!haveEnd || Long.compareUnsigned(next, end) < 0) {
                                end = next;
                                haveEnd = true;
                            }
                            break;
                        }
                    }
                    if (haveEnd && Long.compareUnsigned(end, s.address()) > 0) {
                        chosen.set(i, new Symbol(s.name(), s.address(), end - s.address(), s.info(),
                                s.other(), s.shndx(), s.aliases()));
                    }
                }
            }
            chosen.sort(ParsedElfBinary.BY_ADDRESS);
            return Collections.unmodifiableList(chosen);
        }

        private static Map<String, Symbol> buildNameIndex(List<Symbol> functions, List<Symbol> symtab,
                                                          List<Symbol> dynsym) {
            Map<String, Symbol> byName = new HashMap<>();
            for (Symbol f : functions) {
                putName(byName, f.name(), f);
                for (String a : f.aliases()) {
                    putName(byName, a, f);
                }
            }
            for (boolean defined : new boolean[] {true, false}) {
                for (List<Symbol> table : List.of(symtab, dynsym)) {
                    for (Symbol s : table) {
                        if (s.isUndefined() != defined && !s.name().isEmpty()) {
                            putName(byName, s.name(), s);
                        }
                    }
                }
            }
            return byName;
        }

        private static void putName(Map<String, Symbol> map, String name, Symbol s) {
            map.putIfAbsent(name, s);
            int at = name.indexOf('@');
            if (at > 0) {
                map.putIfAbsent(name.substring(0, at), s);
            }
        }
    }

    private static int bindRank(Symbol s) {
        return switch (s.bind()) {
            case STB_GLOBAL -> 0;
            case STB_WEAK -> 1;
            case STB_LOCAL -> 2;
            default -> 3;
        };
    }

    /** GLOBAL over WEAK over LOCAL, then non-zero size, then no leading '_', then shortest name. */
    static final Comparator<Symbol> PREFERENCE = Comparator
            .comparingInt(ElfParser::bindRank)
            .thenComparing(s -> s.size() == 0)
            .thenComparing(s -> s.name().startsWith("_"))
            .thenComparingInt(s -> s.name().length())
            .thenComparing(Symbol::name);
}
