package edu.mitwpu.bade.app;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

import java.util.ArrayList;
import java.util.List;

/**
 * Program output as lines, keeping only the last {@link #MAX_LINES}. A line not yet ended by a
 * newline stays open, and the next text continues it. Use on the JavaFX thread only.
 */
public final class OutputBuffer {
    public static final int MAX_LINES = 10_000;
    /** Longer lines are wrapped so one huge line cannot stall the list view. */
    static final int MAX_LINE_CHARS = 4_000;

    private final ObservableList<String> lines = FXCollections.observableArrayList();
    private final int maxLines;
    private boolean lastOpen;

    public OutputBuffer() {
        this(MAX_LINES);
    }

    OutputBuffer(int maxLines) {
        this.maxLines = maxLines;
    }

    public ObservableList<String> lines() {
        return lines;
    }

    public void append(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        String[] parts = text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        List<String> added = new ArrayList<>();
        for (int i = 0; i < parts.length; i++) {
            boolean isLast = i == parts.length - 1;
            String p = parts[i];
            if (isLast && p.isEmpty()) {
                lastOpen = false;
                break;
            }
            if (i == 0 && lastOpen && !lines.isEmpty()) {
                String joined = lines.get(lines.size() - 1) + p;
                if (joined.length() <= MAX_LINE_CHARS) {
                    lines.set(lines.size() - 1, joined);
                } else {
                    lines.set(lines.size() - 1, joined.substring(0, MAX_LINE_CHARS));
                    wrap(joined.substring(MAX_LINE_CHARS), added);
                }
            } else {
                wrap(p, added);
            }
            lastOpen = isLast;
        }
        if (!added.isEmpty()) {
            if (added.size() > maxLines) {
                added = added.subList(added.size() - maxLines, added.size());
            }
            int overflow = lines.size() + added.size() - maxLines;
            if (overflow > 0) {
                lines.remove(0, Math.min(overflow, lines.size()));
            }
            lines.addAll(added);
        }
    }

    private static void wrap(String s, List<String> out) {
        if (s.length() <= MAX_LINE_CHARS) {
            out.add(s);
            return;
        }
        for (int i = 0; i < s.length(); i += MAX_LINE_CHARS) {
            out.add(s.substring(i, Math.min(s.length(), i + MAX_LINE_CHARS)));
        }
    }

    /** Appends text as its own line(s), closing any open line first. */
    public void appendLine(String text) {
        if (lastOpen) {
            lastOpen = false;
        }
        append(text + "\n");
    }

    public void clear() {
        lines.clear();
        lastOpen = false;
    }

    public String text() {
        return String.join("\n", lines);
    }
}
