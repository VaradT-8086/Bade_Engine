package edu.mitwpu.bade.debug;

public class GdbNotFoundException extends DebuggerException {
    public GdbNotFoundException(String userMessage) {
        super(userMessage);
    }

    public GdbNotFoundException(String userMessage, Throwable cause) {
        super(userMessage, cause);
    }
}
