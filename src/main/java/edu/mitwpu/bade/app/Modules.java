package edu.mitwpu.bade.app;

import edu.mitwpu.bade.arch.ArchBackend;
import edu.mitwpu.bade.arch.ArchRegistry;
import edu.mitwpu.bade.arch.Disassembler;
import edu.mitwpu.bade.arch.StubDisassembler;
import edu.mitwpu.bade.arch.UnsupportedArchException;
import edu.mitwpu.bade.binary.BinaryAnalyzer;
import edu.mitwpu.bade.binary.ElfParser;
import edu.mitwpu.bade.debug.DebuggerAdapter;
import edu.mitwpu.bade.debug.GdbMiDebugger;
import edu.mitwpu.bade.debug.StubDebugger;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The analysis, disassembly and debugging modules the controller uses. {@link #real()} for
 * normal use, {@link #stubs()} (selected with {@code -Dbade.stubs=true}) to run the UI with
 * fixed data and without GDB.
 *
 * @param gdbCheck returns why the debugger cannot be used, or empty if it can
 */
public record Modules(BinaryAnalyzer analyzer, ArchLookup arch,
                      Function<ArchBackend, DebuggerAdapter> debuggers,
                      Supplier<Optional<String>> gdbCheck, String label) {

    public static final String STUBS_PROPERTY = "bade.stubs";

    @FunctionalInterface
    public interface ArchLookup {
        ArchBackend forMachine(int eMachine) throws UnsupportedArchException;
    }

    public static Modules fromSystemProperties() {
        return Boolean.getBoolean(STUBS_PROPERTY) ? stubs() : real();
    }

    public static Modules real() {
        return new Modules(new ElfParser(), ArchRegistry::forMachine, GdbMiDebugger::new, Modules::checkGdb, "");
    }

    public static Modules stubs() {
        return new Modules(new ElfParser(), m -> new StubBackend(ArchRegistry.forMachine(m)),
                StubDebugger::new, Optional::empty, "stub modules");
    }

    /** Runs {@code gdb --version} once. */
    static Optional<String> checkGdb() {
        try {
            Process p = new ProcessBuilder("gdb", "--version")
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if (!p.waitFor(10, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return Optional.of("GDB did not respond to 'gdb --version'");
            }
            return p.exitValue() == 0 ? Optional.empty()
                    : Optional.of("'gdb --version' failed with exit code " + p.exitValue());
        } catch (IOException e) {
            return Optional.of(GdbMiDebugger.GDB_NOT_FOUND);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.of("Interrupted while checking for GDB");
        }
    }

    /** A real backend whose disassembler is replaced by {@link StubDisassembler}. */
    private record StubBackend(ArchBackend real) implements ArchBackend {
        @Override public String name() { return real.name(); }
        @Override public int elfMachine() { return real.elfMachine(); }
        @Override public List<String> generalRegisters() { return real.generalRegisters(); }
        @Override public String pcRegister() { return real.pcRegister(); }
        @Override public String spRegister() { return real.spRegister(); }
        @Override public Disassembler newDisassembler() { return new StubDisassembler(); }
    }
}
