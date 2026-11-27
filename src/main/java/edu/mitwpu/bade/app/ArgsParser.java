package edu.mitwpu.bade.app;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits the "Arguments" field into separate arguments, like a shell would for the simple cases:
 * whitespace separates, single and double quotes group, and backslash escapes the next character
 * (except inside single quotes).
 */
public final class ArgsParser {
    private ArgsParser() {}

    public static List<String> split(String text) throws IllegalArgumentException {
        List<String> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        StringBuilder cur = new StringBuilder();
        boolean inArg = false;
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote == '\'') {
                if (c == '\'') {
                    quote = 0;
                } else {
                    cur.append(c);
                }
            } else if (quote == '"') {
                if (c == '"') {
                    quote = 0;
                } else if (c == '\\' && i + 1 < text.length() && "\"\\$`".indexOf(text.charAt(i + 1)) >= 0) {
                    cur.append(text.charAt(++i));
                } else {
                    cur.append(c);
                }
            } else if (Character.isWhitespace(c)) {
                if (inArg) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    inArg = false;
                }
            } else {
                inArg = true;
                if (c == '\'' || c == '"') {
                    quote = c;
                } else if (c == '\\' && i + 1 < text.length()) {
                    cur.append(text.charAt(++i));
                } else {
                    cur.append(c);
                }
            }
        }
        if (quote != 0) {
            throw new IllegalArgumentException("Unclosed " + (quote == '"' ? "double" : "single") + " quote in the arguments");
        }
        if (inArg) {
            out.add(cur.toString());
        }
        return out;
    }
}
