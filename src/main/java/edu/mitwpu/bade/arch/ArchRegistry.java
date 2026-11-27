package edu.mitwpu.bade.arch;

import edu.mitwpu.bade.arch.x86.X86_64Backend;

import java.util.Map;

/** Maps an ELF e_machine value to the backend that handles it. */
public final class ArchRegistry {
    private static final Map<Integer, String> MACHINE_NAMES = Map.of(
            3, "x86 (32-bit)",
            40, "ARM",
            62, "x86-64",
            183, "AArch64",
            243, "RISC-V");

    private static final ArchBackend X86_64 = new X86_64Backend();

    private ArchRegistry() {}

    public static ArchBackend forMachine(int eMachine) throws UnsupportedArchException {
        if (eMachine == X86_64.elfMachine()) {
            return X86_64;
        }
        throw new UnsupportedArchException(
                "Unsupported architecture: " + machineName(eMachine)
                        + ". Only x86-64 is supported.");
    }

    /** Human-readable name for an e_machine value, e.g. "AArch64" or "machine 999". */
    public static String machineName(int eMachine) {
        return MACHINE_NAMES.getOrDefault(eMachine, "machine " + eMachine);
    }
}
