package edu.mitwpu.bade.app;

import edu.mitwpu.bade.debug.DebugState;

/** What the user can do right now. The UI enables its buttons from this. */
public enum SessionState {
    /** No binary is open. */
    NO_BINARY("No file"),
    /** A binary is open and not running (the debugger may not have been started yet). */
    IDLE("Not running"),
    /** Starting the debugger or the program, or waiting for GDB to resume it (until the Running event). */
    STARTING("Starting"),
    RUNNING("Running"),
    STOPPED("Paused"),
    EXITED("Exited"),
    /** GDB died; the user can restart the debugger. */
    DEAD("Debugger stopped");

    private final String label;

    SessionState(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public boolean isDebugging() {
        return this == STARTING || this == RUNNING || this == STOPPED;
    }

    static SessionState of(DebugState s) {
        return switch (s) {
            case NOT_STARTED, READY -> IDLE;
            case RUNNING -> RUNNING;
            case STOPPED -> STOPPED;
            case EXITED -> EXITED;
            case DEAD -> DEAD;
        };
    }
}
