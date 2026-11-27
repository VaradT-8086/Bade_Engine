package edu.mitwpu.bade.app;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Result of looking up a source file.
 *
 * @param requested the path recorded in the debug information
 * @param found     the file actually read, if any
 */
public record SourceText(String requested, Optional<Path> found, List<String> lines, Optional<String> error) {
    public SourceText {
        lines = List.copyOf(lines);
    }
}
