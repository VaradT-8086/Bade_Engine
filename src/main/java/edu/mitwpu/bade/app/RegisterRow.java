package edu.mitwpu.bade.app;

/** One row of the Registers view; {@code changed} is true if the value differs from the previous stop. */
public record RegisterRow(String name, long value, boolean changed) {}
