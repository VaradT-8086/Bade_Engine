package edu.mitwpu.bade.arch;

/** Checked exception whose message is shown to the user as-is. */
public class UnsupportedArchException extends Exception {
    public UnsupportedArchException(String userMessage) {
        super(userMessage);
    }

    public UnsupportedArchException(String userMessage, Throwable cause) {
        super(userMessage, cause);
    }
}
