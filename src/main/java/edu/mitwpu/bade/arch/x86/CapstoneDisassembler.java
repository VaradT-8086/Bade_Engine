package edu.mitwpu.bade.arch.x86;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.LongByReference;
import com.sun.jna.ptr.PointerByReference;
import edu.mitwpu.bade.arch.Disassembler;
import edu.mitwpu.bade.arch.DisassemblerUnavailableException;
import edu.mitwpu.bade.arch.Instruction;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * x86-64 disassembler backed by libcapstone through JNA.
 *
 * <p><b>Not thread-safe.</b> Each instance owns one Capstone handle, and Capstone handles must
 * not be shared between threads. Create one instance per worker task and close it afterwards.
 */
public final class CapstoneDisassembler implements Disassembler {
    private static final Logger LOG = Logger.getLogger(CapstoneDisassembler.class.getName());
    static final String INSTALL_HINT =
            "Capstone library not found. Install it with: sudo apt install libcapstone-dev";
    /** Maximum instructions per cs_disasm call, which bounds native memory per call. */
    static final int BATCH = 4096;
    /** System property naming the library to load instead of the defaults (name or absolute path). */
    public static final String LIBRARY_PROPERTY = "bade.capstone.lib";
    private static final List<String> DEFAULT_LIBRARY_NAMES =
            List.of("capstone", "libcapstone.so.5", "libcapstone.so.4");

    /** Loaded libraries and load failures, keyed by the list of names tried. */
    private static final Map<List<String>, CapstoneLib> LIBRARIES = new HashMap<>();
    private static final Map<List<String>, DisassemblerUnavailableException> LOAD_FAILURES = new HashMap<>();
    private static final Set<List<String>> VERIFIED = ConcurrentHashMap.newKeySet();

    private final CapstoneLib cs;
    private final CapstoneLayout layout;
    private final long handle;
    private final String version;
    private final AtomicBoolean closed = new AtomicBoolean();

    private CapstoneDisassembler(CapstoneLib cs, CapstoneLayout layout, long handle, String version) {
        this.cs = cs;
        this.layout = layout;
        this.handle = handle;
        this.version = version;
    }

    /** Opens a disassembler with Intel syntax and SKIPDATA on. */
    public static CapstoneDisassembler open() throws DisassemblerUnavailableException {
        return open(true);
    }

    /** {@code skipData=false} exists so tests can exercise the manual ".byte" fallback. */
    static CapstoneDisassembler open(boolean skipData) throws DisassemblerUnavailableException {
        List<String> names = libraryNames();
        CapstoneLib cs = library(names);
        IntByReference major = new IntByReference();
        IntByReference minor = new IntByReference();
        cs.cs_version(major, minor);
        String version = major.getValue() + "." + minor.getValue();
        CapstoneLayout layout = CapstoneLayout.forMajor(major.getValue()).orElseThrow(() ->
                new DisassemblerUnavailableException("Unsupported Capstone version " + version));

        LongByReference h = new LongByReference();
        int err = cs.cs_open(CapstoneLib.CS_ARCH_X86, CapstoneLib.CS_MODE_64, h);
        if (err != 0) {
            throw new DisassemblerUnavailableException("Capstone could not start: " + cs.cs_strerror(err));
        }
        CapstoneDisassembler d = new CapstoneDisassembler(cs, layout, h.getValue(), version);
        try {
            d.option(CapstoneLib.CS_OPT_SYNTAX, CapstoneLib.CS_OPT_SYNTAX_INTEL);
            if (skipData) {
                d.option(CapstoneLib.CS_OPT_SKIPDATA, CapstoneLib.CS_OPT_ON);
            }
            if (!VERIFIED.contains(names)) {
                d.verifyLayout();
                VERIFIED.add(names);
            }
        } catch (DisassemblerUnavailableException | RuntimeException e) {
            d.close();
            throw e;
        }
        return d;
    }

    /** The names to try: the {@value #LIBRARY_PROPERTY} property if set, else the defaults. */
    static List<String> libraryNames() {
        String override = System.getProperty(LIBRARY_PROPERTY);
        return override == null || override.isBlank() ? DEFAULT_LIBRARY_NAMES : List.of(override.strip());
    }

    private static synchronized CapstoneLib library(List<String> names) throws DisassemblerUnavailableException {
        CapstoneLib loaded = LIBRARIES.get(names);
        if (loaded != null) {
            return loaded;
        }
        DisassemblerUnavailableException failed = LOAD_FAILURES.get(names);
        if (failed != null) {
            throw failed;
        }
        LinkageError last = null;
        for (String name : names) {
            try {
                CapstoneLib lib = Native.load(name, CapstoneLib.class);
                LIBRARIES.put(names, lib);
                return lib;
            } catch (LinkageError e) {   // UnsatisfiedLinkError, or JNA's own native part missing
                last = e;
            }
        }
        LOG.log(Level.WARNING, "libcapstone could not be loaded (tried " + names + ")", last);
        DisassemblerUnavailableException e = new DisassemblerUnavailableException(INSTALL_HINT, last);
        LOAD_FAILURES.put(names, e);
        throw e;
    }

    private void option(int type, long value) throws DisassemblerUnavailableException {
        int err = cs.cs_option(handle, type, value);
        if (err != 0) {
            throw new DisassemblerUnavailableException(
                    "Capstone option " + type + " failed: " + cs.cs_strerror(err));
        }
    }

    /**
     * Decodes "push rbp; ret" and checks every field read through the layout table. A wrong
     * layout (for example an unverified Capstone 5 entry) is rejected here instead of producing
     * garbage later.
     */
    private void verifyLayout() throws DisassemblerUnavailableException {
        byte[] probe = {0x55, (byte) 0xC3};
        PointerByReference ref = new PointerByReference();
        long n = cs.cs_disasm(handle, probe, probe.length, 0x1000, 0, ref);
        if (n != 2) {
            throw layoutError("decoded " + n + " instructions instead of 2");
        }
        Pointer insn = ref.getValue();
        try {
            Pointer first = insn;
            Pointer second = insn.share(layout.sizeofInsn());
            boolean ok = first.getInt(layout.id()) != 0
                    && first.getLong(layout.address()) == 0x1000
                    && (first.getShort(layout.size()) & 0xFFFF) == 1
                    && first.getByte(layout.bytes()) == 0x55
                    && "push".equals(cString(first, layout.mnemonic(), layout.mnemonicLen()))
                    && "rbp".equals(cString(first, layout.opStr(), layout.opStrLen()))
                    && second.getLong(layout.address()) == 0x1001
                    && "ret".equals(cString(second, layout.mnemonic(), layout.mnemonicLen()));
            if (!ok) {
                throw layoutError("fields did not match the expected values");
            }
        } finally {
            cs.cs_free(insn, n);
        }
    }

    private DisassemblerUnavailableException layoutError(String detail) {
        return new DisassemblerUnavailableException("Capstone " + version
                + ": the cs_insn layout check failed (" + detail + "); this Capstone build is not supported");
    }

    @Override
    public List<Instruction> disassemble(byte[] code, long baseAddress) {
        if (closed.get()) {
            throw new IllegalStateException("Disassembler is closed");
        }
        List<Instruction> out = new ArrayList<>();
        if (code == null || code.length == 0) {
            return out;
        }
        try (Memory mem = new Memory(code.length)) {
            mem.write(0, code, 0, code.length);
            int offset = 0;
            while (offset < code.length) {
                int consumed = decodeBatch(mem, code, offset, baseAddress, out);
                if (consumed > 0) {
                    offset += consumed;
                } else {
                    // Capstone decoded nothing here: emit one data byte and continue after it.
                    out.add(dataByte(code, offset, baseAddress));
                    offset += 1;
                }
            }
        }
        return out;
    }

    /** Decodes up to {@link #BATCH} instructions at {@code offset}; returns the bytes consumed. */
    private int decodeBatch(Memory mem, byte[] code, int offset, long base, List<Instruction> out) {
        long remaining = code.length - offset;
        long start = base + offset;
        PointerByReference ref = new PointerByReference();
        long n = cs.cs_disasm(handle, mem.share(offset), remaining, start, BATCH, ref);
        if (n <= 0) {
            return 0;
        }
        Pointer insn = ref.getValue();
        int consumed = 0;
        try {
            long count = Math.min(n, BATCH);
            for (long i = 0; i < count; i++) {
                Pointer p = insn.share(i * layout.sizeofInsn());
                long addr = p.getLong(layout.address());
                int size = p.getShort(layout.size()) & 0xFFFF;
                if (addr != start + consumed || size < 1 || size > layout.bytesLen()
                        || consumed + size > remaining) {
                    LOG.warning(String.format("Capstone returned an inconsistent instruction at 0x%x "
                            + "(size %d); continuing byte by byte", start + consumed, size));
                    break;
                }
                String mnemonic = cString(p, layout.mnemonic(), layout.mnemonicLen());
                String operands = cString(p, layout.opStr(), layout.opStrLen());
                byte[] bytes = Arrays.copyOfRange(code, offset + consumed, offset + consumed + size);
                out.add(new Instruction(addr, bytes, mnemonic, operands, BranchTargets.of(mnemonic, operands)));
                consumed += size;
            }
        } finally {
            cs.cs_free(insn, n);
        }
        return consumed;
    }

    private static Instruction dataByte(byte[] code, int offset, long base) {
        byte b = code[offset];
        return new Instruction(base + offset, new byte[] {b}, ".byte",
                String.format("0x%02x", b & 0xFF), OptionalLong.empty());
    }

    /** Reads a NUL-terminated string from a fixed-size char array inside the struct. */
    private static String cString(Pointer p, int offset, int maxLen) {
        byte[] b = p.getByteArray(offset, maxLen);
        int end = 0;
        while (end < b.length && b[end] != 0) {
            end++;
        }
        return new String(b, 0, end, StandardCharsets.US_ASCII);
    }

    /** "major.minor" of the loaded library. */
    public String version() {
        return version;
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            cs.cs_close(new LongByReference(handle));
        }
    }
}
