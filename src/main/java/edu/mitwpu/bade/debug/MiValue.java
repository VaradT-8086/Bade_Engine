package edu.mitwpu.bade.debug;

import java.util.List;
import java.util.Optional;

/** A GDB/MI value: a C-string constant, a tuple of named results, or a list. */
public sealed interface MiValue {

    /** {@code name=value} inside a tuple, a list, or at the top level of a record. */
    record Result(String name, MiValue value) {}

    record Const(String value) implements MiValue {}

    /** {@code {a="1",b={...}}}. Names are usually unique; lookups return the first match. */
    record Tuple(List<Result> results) implements MiValue {
        public static final Tuple EMPTY = new Tuple(List.of());

        public Tuple {
            results = List.copyOf(results);
        }

        public Optional<MiValue> get(String name) {
            for (Result r : results) {
                if (r.name().equals(name)) {
                    return Optional.of(r.value());
                }
            }
            return Optional.empty();
        }

        /** The value of a {@link Const} field, if present. */
        public Optional<String> string(String name) {
            return get(name).filter(v -> v instanceof Const).map(v -> ((Const) v).value());
        }

        public Optional<Tuple> tuple(String name) {
            return get(name).filter(v -> v instanceof Tuple).map(v -> (Tuple) v);
        }

        public Optional<MiList> list(String name) {
            return get(name).filter(v -> v instanceof MiList).map(v -> (MiList) v);
        }
    }

    /**
     * {@code [v1,v2]} or {@code [name=v1,name=v2]}. For a list of values, {@code results} is empty;
     * for a list of results, {@code values} holds the same values without their names.
     */
    record MiList(List<MiValue> values, List<Result> results) implements MiValue {
        public static final MiList EMPTY = new MiList(List.of(), List.of());

        public MiList {
            values = List.copyOf(values);
            results = List.copyOf(results);
        }

        /** Elements that are tuples, whether bare ({@code [{..}]}) or named ({@code [frame={..}]}). */
        public List<Tuple> tuples() {
            return values.stream().filter(v -> v instanceof Tuple).map(v -> (Tuple) v).toList();
        }

        /** Elements that are C-strings. */
        public List<String> strings() {
            return values.stream().filter(v -> v instanceof Const).map(v -> ((Const) v).value()).toList();
        }
    }
}
