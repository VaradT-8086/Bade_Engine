package edu.mitwpu.bade.arch;

import java.util.Optional;

public record ResolvedAddress(long address, String section, String function,
                              long offsetInFunction, long fileOffset,
                              Optional<SourceLocation> source) {}
