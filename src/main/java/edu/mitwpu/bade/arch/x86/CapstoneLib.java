package edu.mitwpu.bade.arch.x86;

import com.sun.jna.Library;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.LongByReference;
import com.sun.jna.ptr.PointerByReference;

/**
 * JNA binding for the parts of libcapstone that BADE uses. {@code csh} and {@code size_t} are
 * 64-bit on x86-64, so they map to {@code long}. {@code cs_insn} is not mapped as a JNA
 * Structure: its fields are read from the raw pointer at the offsets in {@link CapstoneLayout}.
 */
interface CapstoneLib extends Library {
    int CS_ARCH_X86 = 3;
    int CS_MODE_64 = 8;
    int CS_OPT_SYNTAX = 1;
    int CS_OPT_SYNTAX_INTEL = 1;
    int CS_OPT_SKIPDATA = 5;
    int CS_OPT_ON = 3;

    int  cs_version(IntByReference major, IntByReference minor);
    int  cs_open(int arch, int mode, LongByReference handle);       // csh is size_t
    int  cs_option(long handle, int type, long value);
    long cs_disasm(long handle, byte[] code, long size, long address, long count, PointerByReference insn);
    /** Same native function; takes native memory so long inputs are copied once, not per batch. */
    long cs_disasm(long handle, Pointer code, long size, long address, long count, PointerByReference insn);
    void cs_free(Pointer insn, long count);
    int  cs_close(LongByReference handle);
    int  cs_errno(long handle);
    String cs_strerror(int code);
}
