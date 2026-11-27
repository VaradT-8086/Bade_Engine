package edu.mitwpu.bade.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.FileHandler;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

/** Configures java.util.logging to write to ~/.bade/logs/bade.log, or stderr only if that fails. */
public final class LogSetup {
    private static boolean initialized;

    private LogSetup() {}

    public static synchronized void init() {
        if (initialized) {
            return;
        }
        initialized = true;
        Logger root = Logger.getLogger("");
        try {
            Path dir = Path.of(System.getProperty("user.home"), ".bade", "logs");
            Files.createDirectories(dir);
            FileHandler fh = new FileHandler(dir.resolve("bade.log").toString(), true);
            fh.setFormatter(new SimpleFormatter());
            fh.setLevel(Level.ALL);
            root.addHandler(fh);
        } catch (IOException | SecurityException e) {
            root.log(Level.WARNING, "Cannot write log file; logging to stderr only", e);
        }
    }
}
