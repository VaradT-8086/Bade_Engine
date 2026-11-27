package edu.mitwpu.bade.binary;

import java.util.List;

/**
 * One ELF symbol.
 *
 * @param aliases other names found at the same address after deduplication
 */
public record Symbol(String name, long address, long size, int info, int other, int shndx,
                     List<String> aliases) {
    public static final int STT_FUNC = 2;
    public static final int STT_GNU_IFUNC = 10;
    public static final int SHN_UNDEF = 0;

    public Symbol {
        aliases = List.copyOf(aliases);
    }

    public int type() { return info & 0xF; }
    public int bind() { return (info >>> 4) & 0xF; }
    public boolean isFunction() { return type() == STT_FUNC || type() == STT_GNU_IFUNC; }
    public boolean isUndefined() { return shndx == SHN_UNDEF; }
}
