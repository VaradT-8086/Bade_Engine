package edu.mitwpu.bade.debug;

import java.util.EnumSet;
import java.util.Set;

/** The allowed-state table of BUILD_WORKFLOW 5.4 and its user-facing messages. */
final class StateGuard {
    static final Set<DebugState> BREAKPOINT_STATES = EnumSet.of(DebugState.READY, DebugState.STOPPED, DebugState.EXITED);
    static final Set<DebugState> RUN_STATES = EnumSet.of(DebugState.READY, DebugState.EXITED);
    static final Set<DebugState> STOPPED_ONLY = EnumSet.of(DebugState.STOPPED);
    static final Set<DebugState> RUNNING_ONLY = EnumSet.of(DebugState.RUNNING);
    static final Set<DebugState> KILL_STATES = EnumSet.of(DebugState.RUNNING, DebugState.STOPPED);

    private StateGuard() {}

    /** Throws (without contacting GDB) if {@code state} is not one of {@code allowed}. */
    static void require(DebugState state, Set<DebugState> allowed, String action) throws DebuggerException {
        if (allowed.contains(state)) {
            return;
        }
        String why = switch (state) {
            case NOT_STARTED -> "no program is loaded in the debugger yet";
            case READY -> "the program is not running; press Run first";
            case RUNNING -> "the program is running; press Pause first";
            case STOPPED -> "the program is already running (paused); use Restart instead";
            case EXITED -> "the program has exited; press Run to start it again";
            case DEAD -> "the debugger has stopped working; restart the debugger";
        };
        throw new DebuggerException("Cannot " + action + ": " + why);
    }
}
