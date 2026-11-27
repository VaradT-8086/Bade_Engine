package edu.mitwpu.bade.binary;

import edu.mitwpu.bade.arch.ResolvedAddress;
import edu.mitwpu.bade.arch.SourceLocation;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Immutable result of {@link ElfParser#load}. Thread-safe for reads. */
final class ParsedElfBinary implements ElfBinary {
    private static final Logger LOG = Logger.getLogger(ParsedElfBinary.class.getName());

    static final Comparator<Symbol> BY_ADDRESS = (a, b) -> {
        int c = Long.compareUnsigned(a.address(), b.address());
        return c != 0 ? c : Integer.compare(a.shndx(), b.shndx());
    };

    private final Path path;
    private final ByteSource src;
    private final ElfHeader header;
    private final List<Section> sections;
    private final List<Symbol> functions;
    /** Synthesized {@code name@plt} stubs, sorted by address; found by symbolAt, not in functions(). */
    private final List<Symbol> plt;
    private final Map<String, Symbol> byName;
    private final List<String> warnings;
    private final boolean rel;
    private final Function<ElfBinary, LineResolver> lineResolverFactory;
    private volatile LineResolver lineResolver;

    ParsedElfBinary(Path path, ByteSource src, ElfHeader header, List<Section> sections,
                    List<Symbol> functions, List<Symbol> plt, Map<String, Symbol> byName, List<String> warnings,
                    Function<ElfBinary, LineResolver> lineResolverFactory) {
        this.path = path;
        this.src = src;
        this.header = header;
        this.sections = List.copyOf(sections);
        this.functions = List.copyOf(functions);
        this.plt = List.copyOf(plt);
        this.byName = Map.copyOf(byName);
        this.warnings = List.copyOf(warnings);
        this.rel = header.type() == ElfHeader.ET_REL;
        this.lineResolverFactory = lineResolverFactory;
    }

    @Override public Path path() { return path; }
    @Override public ElfHeader header() { return header; }
    @Override public List<Section> sections() { return sections; }
    @Override public List<Symbol> functions() { return functions; }
    @Override public List<String> warnings() { return warnings; }

    @Override
    public byte[] sectionBytes(Section s) {
        if (s == null || s.isNoBits() || s.bad() || s.size() == 0) {
            return new byte[0];
        }
        return src.copy(s.offset(), s.size());
    }

    @Override
    public Optional<Section> sectionByName(String name) {
        for (Section s : sections) {
            if (s.name().equals(name)) {
                return Optional.of(s);
            }
        }
        return Optional.empty();
    }

    @Override
    public Optional<Section> sectionAt(long staticAddress) {
        return findSection(sections, staticAddress);
    }

    /**
     * Finds the section containing an address. Bad sections are skipped. When several match
     * (relocatable objects start every section at 0; .tbss overlaps later sections), executable
     * sections win, then sections with file contents, then the first in header order.
     */
    static Optional<Section> findSection(List<Section> sections, long addr) {
        Section best = null;
        int bestRank = Integer.MAX_VALUE;
        for (Section s : sections) {
            if (s.bad() || !s.contains(addr)) {
                continue;
            }
            int rank = s.isExecutable() ? 0 : !s.isNoBits() ? 1 : 2;
            if (rank < bestRank) {
                best = s;
                bestRank = rank;
            }
        }
        return Optional.ofNullable(best);
    }

    @Override
    public Optional<Symbol> symbolAt(long staticAddress) {
        Optional<Symbol> f = functionAt(staticAddress);
        return f.isPresent() ? f : pltStubAt(staticAddress);
    }

    private Optional<Symbol> pltStubAt(long addr) {
        int lo = 0;
        int hi = plt.size() - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            Symbol p = plt.get(mid);
            if (Long.compareUnsigned(addr, p.address()) < 0) {
                hi = mid - 1;
            } else if (covers(p, addr)) {
                return Optional.of(p);
            } else {
                lo = mid + 1;
            }
        }
        return Optional.empty();
    }

    private Optional<Symbol> functionAt(long staticAddress) {
        int lo = 0;
        int hi = functions.size() - 1;
        int idx = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (Long.compareUnsigned(functions.get(mid).address(), staticAddress) <= 0) {
                idx = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        if (idx < 0) {
            return Optional.empty();
        }
        if (!rel) {
            Symbol f = functions.get(idx);
            return covers(f, staticAddress) ? Optional.of(f) : Optional.empty();
        }
        Optional<Section> sec = sectionAt(staticAddress);
        if (sec.isEmpty()) {
            return Optional.empty();
        }
        int want = sec.get().index();
        for (int i = idx; i >= 0; i--) {
            Symbol f = functions.get(i);
            if (f.shndx() == want && covers(f, staticAddress)) {
                return Optional.of(f);
            }
        }
        return Optional.empty();
    }

    private static boolean covers(Symbol f, long addr) {
        long d = addr - f.address();
        return d == 0 || (f.size() != 0 && Long.compareUnsigned(d, f.size()) < 0);
    }

    @Override
    public Optional<Symbol> symbolByName(String name) {
        return name == null ? Optional.empty() : Optional.ofNullable(byName.get(name));
    }

    @Override
    public OptionalLong fileOffsetOf(long staticAddress) {
        Optional<Section> sec = sectionAt(staticAddress);
        if (sec.isEmpty() || sec.get().isNoBits()) {
            return OptionalLong.empty();
        }
        Section s = sec.get();
        long off = staticAddress - s.addr() + s.offset();
        return src.inBounds(off, 1) ? OptionalLong.of(off) : OptionalLong.empty();
    }

    @Override
    public ResolvedAddress resolve(long staticAddress) {
        try {
            Optional<Section> sec = sectionAt(staticAddress);
            Optional<Symbol> fn = symbolAt(staticAddress);
            OptionalLong fo = fileOffsetOf(staticAddress);
            Optional<SourceLocation> source = Optional.empty();
            if (sec.isPresent() && sec.get().isExecutable()) {
                source = lineResolver().lookup(staticAddress);
            }
            return new ResolvedAddress(staticAddress,
                    sec.map(Section::name).orElse("?"),
                    fn.map(Symbol::name).orElse("?"),
                    fn.map(f -> staticAddress - f.address()).orElse(0L),
                    fo.orElse(-1),
                    source);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "resolve failed for 0x" + Long.toHexString(staticAddress), e);
            return new ResolvedAddress(staticAddress, "?", "?", 0, -1, Optional.empty());
        }
    }

    private LineResolver lineResolver() {
        LineResolver r = lineResolver;
        if (r == null) {
            synchronized (this) {
                r = lineResolver;
                if (r == null) {
                    r = lineResolverFactory.apply(this);
                    lineResolver = r;
                }
            }
        }
        return r;
    }
}
