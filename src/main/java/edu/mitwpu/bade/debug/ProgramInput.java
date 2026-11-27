package edu.mitwpu.bade.debug;

import java.nio.file.Path;
import java.util.Optional;

/**
 * Optional capability of a {@link DebuggerAdapter}: choosing the program's standard input.
 * Kept separate so the frozen {@code DebuggerAdapter} interface does not change; callers check
 * {@code instanceof ProgramInput}.
 */
public interface ProgramInput {
    /**
     * The file the program reads as stdin from the next {@code run()} on; empty means
     * {@code /dev/null}, so programs that read input get EOF instead of hanging.
     */
    void setStdin(Optional<Path> file) throws DebuggerException;
}
