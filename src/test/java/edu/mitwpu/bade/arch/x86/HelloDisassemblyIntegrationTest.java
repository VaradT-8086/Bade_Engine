package edu.mitwpu.bade.arch.x86;

import edu.mitwpu.bade.arch.Disassembler;
import edu.mitwpu.bade.arch.Instruction;
import edu.mitwpu.bade.binary.ElfBinary;
import edu.mitwpu.bade.binary.ElfParser;
import edu.mitwpu.bade.binary.LineResolver;
import edu.mitwpu.bade.binary.Section;
import edu.mitwpu.bade.binary.Symbol;
import edu.mitwpu.bade.testutil.Samples;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** For every function in a sample, instruction count and addresses match {@code objdump -d}. */
@Tag("integration")
class HelloDisassemblyIntegrationTest {
    private static final Pattern INSN = Pattern.compile("^\\s+([0-9a-f]+):\\t");

    @ParameterizedTest
    @ValueSource(strings = {"hello", "factorial_nopie", "hello_O2", "asm_hello", "lib.so"})
    void matchesObjdump(String sample) throws Exception {
        Path file = Samples.path(sample);
        ElfBinary bin = new ElfParser(b -> LineResolver.NONE).load(file);
        assertFalse(bin.functions().isEmpty());
        try (Disassembler cap = CapstoneDisassembler.open();
             Disassembler obj = new ObjdumpDisassembler("test")) {
            for (Symbol f : bin.functions()) {
                Section sec = bin.sectionAt(f.address()).orElseThrow();
                byte[] all = bin.sectionBytes(sec);
                int from = (int) (f.address() - sec.addr());
                byte[] code = Arrays.copyOfRange(all, from, from + (int) f.size());

                List<Long> want = objdumpAddresses(file, f.address(), f.address() + f.size());
                List<Instruction> got = cap.disassemble(code, f.address());
                assertEquals(want, got.stream().map(Instruction::address).toList(),
                        sample + ": " + f.name() + " (capstone)");
                assertTrue(got.stream().noneMatch(i -> i.mnemonic().equals(".byte")),
                        sample + ": " + f.name() + " has undecoded bytes");

                List<Instruction> fallback = obj.disassemble(code, f.address());
                assertEquals(want, fallback.stream().map(Instruction::address).toList(),
                        sample + ": " + f.name() + " (objdump fallback)");
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"hello"})
    void callTargetsPointAtFunctions(String sample) throws Exception {
        ElfBinary bin = new ElfParser(b -> LineResolver.NONE).load(Samples.path(sample));
        Symbol main = bin.symbolByName("main").orElseThrow();
        Symbol helper = bin.symbolByName("helper").orElseThrow();
        Section text = bin.sectionAt(main.address()).orElseThrow();
        int from = (int) (main.address() - text.addr());
        byte[] code = Arrays.copyOfRange(bin.sectionBytes(text), from, from + (int) main.size());
        try (Disassembler cap = CapstoneDisassembler.open()) {
            assertTrue(cap.disassemble(code, main.address()).stream()
                    .anyMatch(i -> i.mnemonic().equals("call")
                            && i.branchTarget().equals(java.util.OptionalLong.of(helper.address()))),
                    "main calls helper");
        }
    }

    private static List<Long> objdumpAddresses(Path file, long start, long stop) throws Exception {
        ProcessBuilder pb = new ProcessBuilder("objdump", "-d", "-z", "-M", "intel", "--no-show-raw-insn",
                "--start-address=0x" + Long.toHexString(start), "--stop-address=0x" + Long.toHexString(stop),
                file.toString());
        pb.environment().put("LC_ALL", "C");
        pb.redirectErrorStream(true);
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0, out);
        List<Long> addrs = new ArrayList<>();
        for (String line : out.split("\n")) {
            Matcher m = INSN.matcher(line);
            if (m.find()) {
                addrs.add(Long.parseUnsignedLong(m.group(1), 16));
            }
        }
        return addrs;
    }
}
