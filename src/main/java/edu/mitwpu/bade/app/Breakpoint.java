package edu.mitwpu.bade.app;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * A breakpoint the user asked for: either at a static address (gutter clicks, function names,
 * addresses) or at a location GDB resolves itself, such as {@code factorial.c:7}.
 */
public record Breakpoint(OptionalLong address, Optional<String> location) {
    public Breakpoint {
        Objects.requireNonNull(address);
        Objects.requireNonNull(location);
        if (address.isEmpty() == location.isEmpty()) {
            throw new IllegalArgumentException("A breakpoint has either an address or a location");
        }
    }

    public static Breakpoint at(long staticAddress) {
        return new Breakpoint(OptionalLong.of(staticAddress), Optional.empty());
    }

    public static Breakpoint location(String location) {
        return new Breakpoint(OptionalLong.empty(), Optional.of(location.trim()));
    }

    /** Identity: two breakpoints with the same key are the same breakpoint. */
    public String key() {
        return address.isPresent() ? "addr:" + Long.toHexString(address.getAsLong()) : "loc:" + location.get();
    }

    public String describe() {
        return address.isPresent() ? Hex.addr(address.getAsLong()) : location.get();
    }
}
