package edu.mitwpu.bade.debug;

import java.util.OptionalLong;

/** One line of GDB/MI output. */
public sealed interface MiRecord {

    /** {@code token^class,results}: the reply to a command. */
    record Result(OptionalLong token, String resultClass, MiValue.Tuple results) implements MiRecord {}

    /** {@code *class} (exec), {@code +class} (status) or {@code =class} (notify), with results. */
    record Async(OptionalLong token, char kind, String asyncClass, MiValue.Tuple results) implements MiRecord {}

    /** {@code ~"console"}, {@code @"target"} or {@code &"log"} text, already unescaped. */
    record Stream(char kind, String text) implements MiRecord {}

    /** The {@code (gdb)} prompt. */
    record Prompt() implements MiRecord {}
}
