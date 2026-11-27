package edu.mitwpu.bade.binary;

import java.nio.file.Path;

public interface BinaryAnalyzer {
    ElfBinary load(Path file) throws InvalidBinaryException;
}
