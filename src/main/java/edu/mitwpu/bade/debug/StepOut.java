package edu.mitwpu.bade.debug;

/**
 * Optional capability of a {@link DebuggerAdapter}: running until the current function returns
 * (GDB's {@code finish}). Kept separate so the frozen {@code DebuggerAdapter} interface does not
 * change; callers check {@code instanceof StepOut}.
 */
public interface StepOut {
    /** Shown when the program is paused in the outermost frame, where there is no caller to return to. */
    String OUTERMOST = "Already in the outermost function; use Continue";

    /**
     * Resumes until the current function returns, then stops in the caller (a {@code Stopped}
     * event with reason {@code STEP}). Allowed only while stopped.
     *
     * @throws OutermostFrameException if the current frame is the outermost one (for example
     *         {@code main}); the program stays paused
     */
    void stepOut() throws DebuggerException;

    /** Step Out was asked for in the outermost frame. The program is still paused where it was. */
    final class OutermostFrameException extends DebuggerException {
        public OutermostFrameException() {
            super(OUTERMOST);
        }
    }
}
