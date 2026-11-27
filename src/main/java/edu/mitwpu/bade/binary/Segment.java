package edu.mitwpu.bade.binary;

/** One ELF program header (64-bit layout). */
record Segment(int type, int flags, long offset, long vaddr, long filesz, long memsz, long align) {
    static final int PT_LOAD = 1;
    static final int PT_INTERP = 3;
    static final int PF_X = 1;
    static final int PF_W = 2;
}
