package edu.mitwpu.bade.app;

import edu.mitwpu.bade.arch.SourceLocation;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** What the Crash tab shows after the program stops on a signal. */
public record CrashReport(String signal, String explanation, long staticPc, boolean pcInsideBinary,
                          String function, Optional<String> instruction, Optional<SourceLocation> source,
                          List<FrameRow> backtrace, boolean backtraceTruncated) {
    public CrashReport {
        backtrace = List.copyOf(backtrace);
    }

    private static final Map<String, String> DESCRIPTIONS = Map.of(
            "SIGSEGV", "Segmentation fault: the program accessed memory it may not use (for example a NULL pointer)",
            "SIGFPE", "Arithmetic exception (for example an integer division by zero)",
            "SIGABRT", "The program aborted itself (abort() or a failed assert)",
            "SIGBUS", "Bus error: misaligned or invalid physical memory access",
            "SIGILL", "Illegal instruction",
            "SIGTRAP", "Trace or breakpoint trap",
            "SIGINT", "Interrupted");

    public static String describe(String signal) {
        return DESCRIPTIONS.getOrDefault(signal, "The program received signal " + signal);
    }
}
