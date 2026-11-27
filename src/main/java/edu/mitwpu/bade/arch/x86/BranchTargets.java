package edu.mitwpu.bade.arch.x86;

import java.util.OptionalLong;
import java.util.regex.Pattern;

/** Finds the target of direct x86 branches from the Intel-syntax text. */
final class BranchTargets {
    private static final Pattern HEX_IMMEDIATE = Pattern.compile("0x[0-9a-f]+");
    private static final String[] PREFIXES = {"bnd ", "notrack "};

    private BranchTargets() {}

    /**
     * A target exists when the mnemonic is a jump ({@code j*}), {@code call} or {@code loop*}, and
     * the operand text is exactly a hex immediate. Indirect forms ({@code call rax},
     * {@code jmp qword ptr [rip + 0x2fe2]}) have no static target.
     */
    static OptionalLong of(String mnemonic, String operands) {
        String m = mnemonic;
        for (String p : PREFIXES) {
            if (m.startsWith(p)) {
                m = m.substring(p.length());
            }
        }
        boolean branch = m.startsWith("j") || m.equals("call") || m.startsWith("loop");
        if (!branch || !HEX_IMMEDIATE.matcher(operands).matches() || operands.length() > 18) {
            return OptionalLong.empty();
        }
        return OptionalLong.of(Long.parseUnsignedLong(operands.substring(2), 16));
    }
}
