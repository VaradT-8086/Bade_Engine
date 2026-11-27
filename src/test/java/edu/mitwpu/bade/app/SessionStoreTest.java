package edu.mitwpu.bade.app;

import edu.mitwpu.bade.arch.SourceLocation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.*;

class SessionStoreTest {
    @TempDir
    Path dir;

    SessionStore.Saved sample(Path bin, String sha) {
        return new SessionStore.Saved(bin, sha, List.of(
                new SessionStore.SavedBreakpoint(OptionalLong.of(0x1149), Optional.of(new SourceLocation("/src/a \"b\".c", 4)), Optional.empty()),
                new SessionStore.SavedBreakpoint(OptionalLong.of(0x1200), Optional.empty(), Optional.empty()),
                new SessionStore.SavedBreakpoint(OptionalLong.empty(), Optional.empty(), Optional.of("x.c:9"))),
                List.of(0x1000L, 0xffffffffffff0000L), OptionalLong.of(0x1183));
    }

    @Test
    void roundTrips() throws Exception {
        Path bin = dir.resolve("my prog");
        Files.writeString(bin, "binary");
        String sha = SessionStore.sha256(bin);
        assertEquals(64, sha.length());
        SessionStore store = new SessionStore(dir.resolve("sessions"));
        Path file = store.save(sample(bin, sha));
        assertTrue(file.getFileName().toString().startsWith("my_prog-" + sha.substring(0, 12)), file.toString());
        assertEquals(sample(bin, sha), store.load(file));
        try (var s = Files.list(store.directory())) {
            assertEquals(1, s.count(), "no temp file left behind");
        }
    }

    @Test
    void corruptFilesAreRejectedAndLeftUntouched() throws Exception {
        SessionStore store = new SessionStore(dir);
        String[] bad = {"", "{", "[]", "{\"version\": 1}", "{\"version\": 2, \"binary\": \"/x\"}",
                "{\"version\": 1, \"binary\": \"/x\", \"sha256\": \"zz\", \"breakpoints\": []}",
                "{\"version\": 1, \"binary\": \"/x\", \"sha256\": \"" + "a".repeat(64) + "\", \"breakpoints\": [{}]}",
                "{\"version\": 1, \"binary\": \"/x\", \"sha256\": \"" + "a".repeat(64) + "\", \"breakpoints\": [{\"address\": 5}]}",
                "{\"version\": 1} trailing", "[".repeat(100)};
        for (String text : bad) {
            Path f = dir.resolve("bad.json");
            Files.writeString(f, text);
            assertThrows(SessionStore.SessionFormatException.class, () -> store.load(f), text);
            assertEquals(text, Files.readString(f));
        }
    }

    @Test
    void writesReadableJson() {
        String json = SessionStore.toJson(sample(Path.of("/bin/x"), "a".repeat(64)));
        assertTrue(json.contains("\"file\": \"/src/a \\\"b\\\".c\""), json);
        assertTrue(json.contains("\"address\": \"0x1149\""), json);
        assertTrue(json.contains("\"lastAddress\": \"0x1183\""), json);
    }
}
