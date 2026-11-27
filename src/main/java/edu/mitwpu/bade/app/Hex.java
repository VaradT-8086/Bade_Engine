package edu.mitwpu.bade.app;

import java.util.OptionalLong;

/** Formatting and parsing of addresses and bytes for display. */
public final class Hex {
    private Hex() {}

    public static String addr(long a) {
        return "0x" + Long.toHexString(a);
    }

    public static String bytes(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 3);
        for (int i = 0; i < b.length; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(Character.forDigit((b[i] >> 4) & 0xF, 16)).append(Character.forDigit(b[i] & 0xF, 16));
        }
        return sb.toString();
    }

    /** Parses "0x1139", "1139h"-free plain hex with a 0x prefix, or a decimal number. */
    public static OptionalLong parse(String text) {
        if (text == null) {
            return OptionalLong.empty();
        }
        String t = text.trim().toLowerCase(java.util.Locale.ROOT);
        if (t.startsWith("*")) {
            t = t.substring(1).trim();
        }
        try {
            if (t.startsWith("0x") && t.length() > 2 && t.length() <= 18) {
                return OptionalLong.of(Long.parseUnsignedLong(t.substring(2), 16));
            }
            if (!t.isEmpty() && t.length() <= 19 && t.chars().allMatch(Character::isDigit)) {
                return OptionalLong.of(Long.parseLong(t));
            }
        } catch (NumberFormatException e) {
            return OptionalLong.empty();
        }
        return OptionalLong.empty();
    }
}
