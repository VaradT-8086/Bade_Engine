package edu.mitwpu.bade.debug;

/** A debugger operation failed; the message is shown to the user as-is. */
public class DebuggerException extends Exception {
    public DebuggerException(String userMessage) {
        super(userMessage);
    }

    public DebuggerException(String userMessage, Throwable cause) {
        super(userMessage, cause);
    }
}
