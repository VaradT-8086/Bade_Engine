package edu.mitwpu.bade.testutil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.fail;

/** Locates the compiled sample programs (built by {@code make -C samples}). */
public final class Samples {
    public static final Path BUILD_DIR = Path.of("samples", "build").toAbsolutePath();

    private Samples() {}

    public static Path path(String name) {
        Path p = BUILD_DIR.resolve(name);
        if (!Files.isRegularFile(p)) {
            fail("Sample " + p + " is missing. Build the samples first: make -C samples");
        }
        return p;
    }

    /** Every regular file in samples/build. */
    public static List<Path> all() {
        if (!Files.isDirectory(BUILD_DIR)) {
            fail("Samples are not built. Run: make -C samples");
        }
        try (Stream<Path> s = Files.list(BUILD_DIR)) {
            return s.filter(Files::isRegularFile).sorted().toList();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
