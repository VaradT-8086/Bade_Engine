package edu.mitwpu.bade.arch;

import java.util.Optional;

public record StackFrame(int level, long address, String function,
                         Optional<SourceLocation> source) {}
