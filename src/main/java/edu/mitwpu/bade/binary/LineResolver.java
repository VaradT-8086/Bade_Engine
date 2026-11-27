package edu.mitwpu.bade.binary;

import edu.mitwpu.bade.arch.SourceLocation;

import java.util.Optional;

/** Maps a static address to a source file and line. */
public interface LineResolver {
    /** A resolver that never finds a source line. */
    LineResolver NONE = staticAddress -> Optional.empty();

    Optional<SourceLocation> lookup(long staticAddress);
}
