package edu.mitwpu.bade.arch;

/**
 * A disassembler used in place of the preferred one (for example because a native library is
 * missing). The UI shows {@link #notice()} in the status bar.
 */
public interface FallbackDisassembler extends Disassembler {
    String notice();
}
