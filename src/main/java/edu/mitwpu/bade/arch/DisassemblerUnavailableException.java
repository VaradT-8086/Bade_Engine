package edu.mitwpu.bade.arch;

/** Checked exception whose message is shown to the user as-is. */
public class DisassemblerUnavailableException extends Exception {
    public DisassemblerUnavailableException(String userMessage) {
        super(userMessage);
    }

    public DisassemblerUnavailableException(String userMessage, Throwable cause) {
        super(userMessage, cause);
    }
}
