package edu.mitwpu.bade.app;

import edu.mitwpu.bade.arch.SourceLocation;

import java.util.Optional;

/**
 * One call-stack frame for display.
 *
 * @param staticAddress the frame address converted to a static address
 * @param insideBinary  false if the address is in a shared library or other mapping
 */
public record FrameRow(int level, long staticAddress, String function, Optional<SourceLocation> source,
                       boolean insideBinary) {
    public String describe() {
        StringBuilder sb = new StringBuilder();
        sb.append('#').append(level).append("  ").append(function == null ? "??" : function);
        sb.append("  ").append(insideBinary ? Hex.addr(staticAddress) : "[outside the binary]");
        source.ifPresent(s -> sb.append("  ").append(fileName(s.file())).append(':').append(s.line()));
        return sb.toString();
    }

    static String fileName(String path) {
        int i = path.lastIndexOf('/');
        return i >= 0 ? path.substring(i + 1) : path;
    }
}
