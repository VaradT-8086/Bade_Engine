package edu.mitwpu.bade.app;

import javafx.application.Application;

/**
 * Plain entry point (not an Application subclass), so the shaded JAR starts without the
 * "JavaFX runtime components are missing" error.
 */
public final class Launcher {
    private Launcher() {}

    public static void main(String[] args) {
        try {
            Application.launch(BadeApp.class, args);
        } catch (UnsupportedOperationException | IllegalStateException e) {
            if (looksHeadless(e)) {
                System.err.println("No graphical display found. Run from a desktop session.");
                return;
            }
            throw e;
        }
    }

    private static boolean looksHeadless(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String m = String.valueOf(t.getMessage()).toLowerCase();
            if (m.contains("display") || m.contains("toolkit")) {
                return true;
            }
        }
        return false;
    }
}
