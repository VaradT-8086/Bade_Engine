package edu.mitwpu.bade.binary;

import edu.mitwpu.bade.arch.SourceLocation;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Demo line resolver that runs {@code addr2line} (an allowed fallback, see BUILD_WORKFLOW 6.5).
 * Results are cached per address. If addr2line is missing every lookup returns empty.
 */
public final class Addr2LineResolver implements LineResolver {
    private static final Logger LOG = Logger.getLogger(Addr2LineResolver.class.getName());
    private static final long TIMEOUT_MS = 2000;
    private static final AtomicBoolean MISSING_LOGGED = new AtomicBoolean();

    private final Path binary;
    private final String executable;
    private final Map<Long, Optional<SourceLocation>> cache = new ConcurrentHashMap<>();
    private volatile boolean unavailable;

    public Addr2LineResolver(Path binary) {
        this(binary, "addr2line");
    }

    /** For tests: use a different executable name. */
    Addr2LineResolver(Path binary, String executable) {
        this.binary = binary;
        this.executable = executable;
    }

    @Override
    public Optional<SourceLocation> lookup(long staticAddress) {
        if (unavailable) {
            return Optional.empty();
        }
        Optional<SourceLocation> cached = cache.get(staticAddress);
        if (cached != null) {
            return cached;
        }
        Optional<SourceLocation> result = run(staticAddress);
        cache.put(staticAddress, result);
        return result;
    }

    private Optional<SourceLocation> run(long staticAddress) {
        ProcessBuilder pb = new ProcessBuilder(executable, "-e", binary.toString(), "-f", "-C", "-i",
                "0x" + Long.toHexString(staticAddress));
        pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process p;
        try {
            p = pb.start();
        } catch (IOException e) {
            unavailable = true;
            if (MISSING_LOGGED.compareAndSet(false, true)) {
                LOG.log(Level.WARNING, "addr2line not available; source lines are disabled", e);
            }
            return Optional.empty();
        }
        try (InputStream in = p.getInputStream()) {
            if (!p.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                LOG.warning("addr2line timed out for 0x" + Long.toHexString(staticAddress));
                return Optional.empty();
            }
            String out = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return parse(out);
        } catch (IOException e) {
            LOG.log(Level.FINE, "addr2line output could not be read", e);
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            p.destroyForcibly();
            return Optional.empty();
        }
    }

    /** Parses "function\nfile:line\n..." output; the first location wins. */
    static Optional<SourceLocation> parse(String output) {
        List<String> lines = output.lines().toList();
        if (lines.size() < 2) {
            return Optional.empty();
        }
        String loc = lines.get(1).trim();
        int disc = loc.indexOf(" (discriminator");
        if (disc >= 0) {
            loc = loc.substring(0, disc);
        }
        int colon = loc.lastIndexOf(':');
        if (colon <= 0) {
            return Optional.empty();
        }
        String file = loc.substring(0, colon);
        String lineText = loc.substring(colon + 1);
        if (file.equals("??")) {
            return Optional.empty();
        }
        try {
            int line = Integer.parseInt(lineText);
            return line > 0 ? Optional.of(new SourceLocation(file, line)) : Optional.empty();
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
