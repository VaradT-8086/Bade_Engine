package edu.mitwpu.bade.app;

import java.util.Optional;

/** Bytes for the Hex view, starting at a static address. */
public record HexBlock(long address, byte[] bytes, boolean fromMemory, Optional<String> message) {}
