package edu.mitwpu.bade.binary;

/**
 * Fields of the ELF file header the application uses.
 *
 * @param type       e_type (ET_REL=1, ET_EXEC=2, ET_DYN=3, ET_CORE=4)
 * @param machine    e_machine
 * @param entry      e_entry (static address)
 * @param isPie      ET_DYN with a PT_INTERP segment
 * @param elfClass   EI_CLASS (2 = 64-bit)
 * @param endianness EI_DATA (1 = little-endian)
 */
public record ElfHeader(int type, int machine, long entry, boolean isPie,
                        int elfClass, int endianness) {
    public static final int ET_REL = 1;
    public static final int ET_EXEC = 2;
    public static final int ET_DYN = 3;
    public static final int ET_CORE = 4;
}
