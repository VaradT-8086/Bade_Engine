package edu.mitwpu.bade.binary;

/** The one place that chooses the line resolver implementation. */
public final class LineResolvers {
    private LineResolvers() {}

    /**
     * Returns the resolver for a binary. Binaries without a .debug_line section get
     * {@link LineResolver#NONE}. Others use {@link Addr2LineResolver} (the allowed demo fallback)
     * until a DWARF line-table parser replaces it.
     */
    public static LineResolver forBinary(ElfBinary binary) {
        if (binary.sectionByName(".debug_line").isEmpty()) {
            return LineResolver.NONE;
        }
        return new Addr2LineResolver(binary.path());
    }
}
