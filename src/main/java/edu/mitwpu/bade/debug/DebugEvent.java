package edu.mitwpu.bade.debug;

import edu.mitwpu.bade.arch.SourceLocation;

import java.util.Optional;
import java.util.OptionalInt;

public sealed interface DebugEvent {
    record Stopped(StopReason reason, long pc, Optional<String> signal,
                   Optional<SourceLocation> source) implements DebugEvent {}
    record Running() implements DebugEvent {}
    record Exited(OptionalInt exitCode) implements DebugEvent {}
    record Output(String text) implements DebugEvent {}
    record Error(String message, boolean fatal) implements DebugEvent {}
}
