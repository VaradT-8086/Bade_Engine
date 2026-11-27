package edu.mitwpu.bade.binary;

/**
 * One ELF section header, or a pseudo-section built from a PT_LOAD segment when the file
 * has no usable section headers.
 *
 * @param index section header index; pseudo-sections use negative indices (-1, -2, ...)
 * @param bad   true when offset/size point past the end of the file; its bytes are then unavailable
 */
public record Section(int index, String name, int type, long flags, long addr, long offset, long size,
                      int link, int info, long addralign, long entsize, boolean bad) {
    public static final int SHT_NULL = 0;
    public static final int SHT_PROGBITS = 1;
    public static final int SHT_SYMTAB = 2;
    public static final int SHT_STRTAB = 3;
    public static final int SHT_NOBITS = 8;
    public static final int SHT_DYNSYM = 11;

    public static final long SHF_WRITE = 0x1;
    public static final long SHF_ALLOC = 0x2;
    public static final long SHF_EXECINSTR = 0x4;
    public static final long SHF_COMPRESSED = 0x800;

    public boolean isNoBits() { return type == SHT_NOBITS; }
    public boolean isAlloc() { return (flags & SHF_ALLOC) != 0; }
    public boolean isExecutable() { return (flags & SHF_EXECINSTR) != 0; }
    public boolean isPseudo() { return index < 0; }

    /**
     * True if the static address lies inside this section's address range.
     * Only sections that occupy memory (SHF_ALLOC) have an address range. Address 0 is valid:
     * in a relocatable object every section starts at 0 and addresses are section-relative.
     */
    public boolean contains(long staticAddress) {
        return isAlloc() && size != 0
                && Long.compareUnsigned(staticAddress, addr) >= 0
                && Long.compareUnsigned(staticAddress - addr, size) < 0;
    }
}
