package edu.mitwpu.bade.binary;

/**
 * One ELF section header (or a pseudo-section built from a PT_LOAD segment).
 *
 * @param bad true when offset/size point past the end of the file; its bytes are then unavailable
 */
public record Section(String name, int type, long flags, long addr, long offset, long size,
                      int link, int info, long addralign, long entsize, boolean bad) {
    public static final int SHT_NOBITS = 8;

    public boolean isNoBits() { return type == SHT_NOBITS; }

    /** True if the static address lies inside this section's address range. */
    public boolean contains(long staticAddress) {
        return addr != 0 && Long.compareUnsigned(staticAddress, addr) >= 0
                && Long.compareUnsigned(staticAddress - addr, size) < 0;
    }
}
