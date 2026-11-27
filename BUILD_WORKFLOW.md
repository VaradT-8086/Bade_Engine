# BUILD_WORKFLOW.md: Interactive Binary Analysis and Debugging Environment

**Instructions for Claude Code.** Build this project in this folder, phase by phase, in the order below. Each phase ends with a **Gate**: commands that must pass before you start the next phase. Commit after every gate passes. If a gate fails and you cannot fix it in a reasonable number of attempts, stop and report what fails, with the output. Do not skip, disable or weaken a test to make a gate pass.

The full design rationale is in the team's design doc. This file is self-contained: everything you need to build is here.

---

## 0. Ground rules

1. **Target:** Linux x86-64 (Ubuntu 22.04+). Java 17+, JavaFX 21, Maven, JNA, Capstone (system library), GDB with the MI interface.
2. **Ship only the x86-64 backend**, but keep every interface architecture-neutral. No x86 names, register lists or Capstone constants outside `edu.mitwpu.bade.arch.x86`.
3. **Never trust input.** Every offset, size, index and count read from a binary or from GDB is bounds-checked before use. Malformed input becomes a typed exception with a human-readable message, never an `ArrayIndexOutOfBoundsException`, `NullPointerException` or hang.
4. **Never block the JavaFX thread.** Parsing, disassembly and all GDB I/O run off the UI thread. UI updates go through `Platform.runLater`.
5. **Every failure is visible and recoverable.** The user sees a clear message (dialog, status bar or Output pane), and the app returns to a usable state. Never `System.exit` on an error, and never swallow an exception silently (log it at least).
6. **The one address rule:** every address the UI stores or shows is a *static* (file virtual) address. Runtime addresses from GDB are converted once, in the controller, with `AddressTranslator`.
7. **Run the target only under GDB.** The app never executes the user's binary directly.
8. **Do not shell out** to `readelf`, `objdump`, `hexdump` or `addr2line` in production code, except the two explicitly marked fallbacks (sections 5.4 and 6.5). Tests may call them as oracles.
9. Keep dependencies to the list in Phase 1. Ask before adding any other library.
10. Log with `java.util.logging` to `~/.bade/logs/bade.log` (create the folder if missing; if it cannot be created, log to stderr only).

---

## Phase 0: Environment check

Create `scripts/check-env.sh` (executable, `set -u`, never `set -e` so it reports everything). It checks each item and prints `OK` / `MISSING` with the install hint, then exits non-zero if anything required is missing.

| Check | Command | Required | Hint if missing |
|---|---|---|---|
| JDK 17+ | `java -version`, parse major | yes | `sudo apt install openjdk-17-jdk` |
| Maven | `mvn -v` | yes | `sudo apt install maven` |
| GDB 9+ (MI3) | `gdb --version` | yes | `sudo apt install gdb` |
| GCC + make | `gcc --version`, `make --version` | yes | `sudo apt install build-essential` |
| Capstone library | `ldconfig -p \| grep libcapstone` | yes | `sudo apt install libcapstone-dev` |
| Capstone headers | `/usr/include/capstone/capstone.h` exists | yes (for layout check) | same as above |
| binutils (test oracles) | `readelf`, `objdump`, `addr2line` | yes for tests | `sudo apt install binutils` |
| NASM | `nasm -v` | optional | `sudo apt install nasm` |
| Display | `$DISPLAY` or `$WAYLAND_DISPLAY` set | warn only | the UI needs a desktop session |
| ptrace | `/proc/sys/kernel/yama/ptrace_scope` value | warn if 3 | value 3 blocks debugging entirely |

Also create `scripts/capstone-layout.c`. It prints `cs_version()` major and minor, `sizeof(cs_insn)`, and `offsetof` for `id`, `address`, `size`, `bytes`, `mnemonic`, `op_str`, plus `sizeof(((cs_insn*)0)->bytes)`. `check-env.sh` compiles it with `gcc scripts/capstone-layout.c -lcapstone -o build/capstone-layout` and prints the result.

**Gate 0:** `scripts/check-env.sh` exits 0. **Record the printed Capstone layout in `docs/capstone-layout.txt`** and use those exact numbers in Phase 4. If a required tool is missing, stop and tell the user which `apt install` command to run.

---

## Phase 1: Project skeleton and frozen interfaces

### 1.1 Layout

```
bade/                       (this folder)
  pom.xml
  scripts/                  check-env.sh, capstone-layout.c
  samples/                  Makefile + sample programs (Phase 2)
  docs/                     capstone-layout.txt, user-guide.md
  src/main/java/edu/mitwpu/bade/
    arch/                   shared records, ArchBackend, Disassembler, ArchRegistry, exceptions
    arch/x86/               X86_64Backend, CapstoneLib (JNA), CapstoneDisassembler, ObjdumpDisassembler
    binary/                 BinaryAnalyzer, ElfBinary, ElfParser, Section, Symbol, ElfHeader, AddressTranslator, LineResolver
    debug/                  DebuggerAdapter, GdbMiDebugger, MiParser, MiValue, DebugEvent, StopReason, exceptions
    app/                    AppState, AppController, SessionState, SessionStore, BadeApp (main)
    ui/                     MainWindow and one class per view
  src/test/java/edu/mitwpu/bade/...
  src/test/resources/mi/    recorded GDB/MI transcripts
  src/test/resources/elf/   hand-made malformed ELF files (Phase 3)
```

### 1.2 pom.xml

- `maven.compiler.release` = 17, UTF-8.
- Dependencies: `org.openjfx:javafx-controls:21.0.5`, `net.java.dev.jna:jna:5.14.0`, `org.junit.jupiter:junit-jupiter:5.10.2` (test).
- Plugins: `maven-surefire-plugin` 3.2.5; `org.openjfx:javafx-maven-plugin:0.0.8` with `mainClass` `edu.mitwpu.bade.app.Launcher`; `maven-shade-plugin` 3.5.1 for a runnable JAR (Phase 8).
- `Launcher` is a plain class whose `main` calls `Application.launch(BadeApp.class)`. This avoids the "JavaFX runtime components are missing" error when running the shaded JAR.
- Tag tests that need GDB or the samples with `@Tag("integration")`. `mvn test` runs only unit tests; `mvn verify -Pintegration` runs everything.

### 1.3 Interfaces (copy exactly)

Package `edu.mitwpu.bade.arch`:

```java
public record Instruction(long address, byte[] bytes, String mnemonic,
                          String operands, OptionalLong branchTarget) {
    public int size() { return bytes.length; }
}
public record RegisterValue(String name, long value) {}
public record SourceLocation(String file, int line) {}
public record StackFrame(int level, long address, String function,
                         Optional<SourceLocation> source) {}
public record ResolvedAddress(long address, String section, String function,
                              long offsetInFunction, long fileOffset,
                              Optional<SourceLocation> source) {}

public interface Disassembler extends AutoCloseable {
    /** Never throws on bad bytes: undecodable bytes become ".byte" instructions. */
    List<Instruction> disassemble(byte[] code, long baseAddress);
    @Override void close();
}
public interface ArchBackend {
    String name();
    int elfMachine();
    List<String> generalRegisters();
    String pcRegister();
    String spRegister();
    Disassembler newDisassembler() throws DisassemblerUnavailableException;
}
public final class ArchRegistry {
    public static ArchBackend forMachine(int eMachine) throws UnsupportedArchException;
}
```

Package `edu.mitwpu.bade.binary`:

```java
public interface BinaryAnalyzer {
    ElfBinary load(Path file) throws InvalidBinaryException;
}
public interface ElfBinary {
    Path path();
    ElfHeader header();                 // type, machine, entry, isPie, class, endianness
    List<Section> sections();
    List<Symbol> functions();           // sorted by address, deduplicated
    List<String> warnings();            // non-fatal problems found while parsing
    byte[] sectionBytes(Section s);     // empty array for SHT_NOBITS
    Optional<Section> sectionByName(String name);
    Optional<Section> sectionAt(long staticAddress);
    Optional<Symbol> symbolAt(long staticAddress);
    Optional<Symbol> symbolByName(String name);
    OptionalLong fileOffsetOf(long staticAddress);
    ResolvedAddress resolve(long staticAddress);   // never throws; unknown parts are "?"
}
public final class AddressTranslator {
    public void setLoadBase(long base);
    public long loadBase();
    public long toStatic(long runtime);
    public long toRuntime(long staticAddr);
}
```

Package `edu.mitwpu.bade.debug`:

```java
public interface DebuggerAdapter extends AutoCloseable {
    void start(Path binary, List<String> args) throws DebuggerException;
    int  insertBreakpoint(String location) throws DebuggerException;
    void removeBreakpoint(int id) throws DebuggerException;
    void run() throws DebuggerException;
    void cont() throws DebuggerException;
    void stepOver() throws DebuggerException;
    void stepInto() throws DebuggerException;
    void stepInstruction() throws DebuggerException;
    void interrupt() throws DebuggerException;
    void kill() throws DebuggerException;
    List<RegisterValue> readRegisters() throws DebuggerException;
    byte[] readMemory(long runtimeAddress, int length) throws DebuggerException;
    List<StackFrame> backtrace(int maxFrames) throws DebuggerException;
    OptionalLong loadBase();
    DebugState state();               // NOT_STARTED, READY, RUNNING, STOPPED, EXITED, DEAD
    void addListener(Consumer<DebugEvent> listener);
    @Override void close();           // always safe to call, even twice
}
public sealed interface DebugEvent {
    record Stopped(StopReason reason, long pc, Optional<String> signal,
                   Optional<SourceLocation> source) implements DebugEvent {}
    record Running() implements DebugEvent {}
    record Exited(OptionalInt exitCode) implements DebugEvent {}
    record Output(String text) implements DebugEvent {}
    record Error(String message, boolean fatal) implements DebugEvent {}
}
public enum StopReason { BREAKPOINT, STEP, SIGNAL, INTERRUPTED, OTHER }
```

Exceptions (all checked, each with a user-facing message): `InvalidBinaryException`, `UnsupportedArchException`, `DisassemblerUnavailableException`, `DebuggerException`, `GdbNotFoundException extends DebuggerException`.

Provide stub implementations (`StubDisassembler`, `StubDebugger`) that return fixed data, so the UI can be built and run before the real modules exist.

**Gate 1:** `mvn -q compile` and `mvn -q test` pass (zero tests is fine). `grep -rn "capstone\|rip\|rax" src/main/java --include=*.java | grep -v "/arch/x86/"` returns nothing.

---

## Phase 2: Sample programs

`samples/Makefile` builds every sample with `-g -O0` into `samples/build/`. `make -C samples` is idempotent; `make -C samples clean` removes the build.

| Sample | What it does | Used to test |
|---|---|---|
| `hello.c` | prints, calls one helper | basic load, disassembly, breakpoints |
| `factorial.c` | recursive factorial(6) | stepping, stack depth |
| `factorial_nopie` | same source, `-no-pie` | static == runtime addresses |
| `crash_null.c` | writes through a NULL pointer | SIGSEGV |
| `divzero.c` | integer divide by zero (use `volatile` so it is not folded) | SIGFPE |
| `abort.c` | calls `abort()` | SIGABRT |
| `stack_overflow.c` | unbounded recursion | very deep backtrace |
| `infinite_loop.c` | loops forever | interrupt |
| `reads_stdin.c` | calls `scanf` | program waiting for input |
| `args.c` | prints `argv` | program arguments |
| `hello_stripped` | `hello` passed through `strip` | no `.symtab` |
| `hello_O2` | `hello.c` with `-O2` | optimized code |
| `asm_hello.asm` | NASM, `_start`, write + exit syscalls (skip with a warning if NASM is missing) | hand-written assembly, no libc |
| `lib.so` | `-shared -fPIC` | ET_DYN that is not runnable |
| `hello.o` | `-c` only | relocatable object |

**Gate 2:** `make -C samples` succeeds; `file samples/build/*` shows the expected types.

---

## Phase 3: M1 Binary Analysis Engine

Read the file into a little-endian `ByteBuffer` (memory-map with `FileChannel.map` for files over 64 MB). Wrap every read in a helper that checks `offset >= 0 && offset + length <= fileSize`, using `Math.addExact` to catch overflow, and throws `InvalidBinaryException("Truncated or corrupt ELF: <field> at offset 0x..")` otherwise.

### 3.1 Parsing

- **Header:** magic `7F 45 4C 46`; `EI_CLASS` 2 (64-bit); `EI_DATA` 1 (little-endian). Offsets: `e_type` 0x10, `e_machine` 0x12, `e_entry` 0x18, `e_phoff` 0x20, `e_shoff` 0x28, `e_shentsize` 0x3A, `e_shnum` 0x3C, `e_shstrndx` 0x3E. `isPie = e_type == ET_DYN(3) && has PT_INTERP`.
- **Sections:** 64-byte entries: name(4) type(4) flags(8) addr(8) offset(8) size(8) link(4) info(4) addralign(8) entsize(8).
- **Symbols:** 24-byte entries: name(4) info(1) other(1) shndx(2) value(8) size(8). Function when `(info & 0xF)` is `STT_FUNC` (2) or `STT_GNU_IFUNC` (10).
- **File offset:** `fileOffset = addr - section.addr + section.offset` for the section containing `addr`, if it is not `SHT_NOBITS`.

### 3.2 Edge cases (each needs a unit test)

| Case | Required behaviour |
|---|---|
| File missing, a directory, or unreadable | `InvalidBinaryException("Cannot read <path>: <reason>")` |
| Empty file or shorter than 64 bytes | `InvalidBinaryException("Not an ELF file (too small)")` |
| Wrong magic (script, PE `.exe`, text) | "Not an ELF file". If it starts with `MZ`, say "This is a Windows PE file; only Linux ELF is supported" |
| 32-bit ELF | "32-bit ELF is not supported; rebuild with -m64" |
| Big-endian ELF | "Big-endian ELF is not supported" |
| Machine other than x86-64 (e.g. ARM64) | Load headers, sections and symbols normally; `ArchRegistry` throws `UnsupportedArchException`; UI shows structure but says "Disassembly not available for <machine name>" |
| `ET_REL` (`.o`) | Load and disassemble; warning "Relocatable object: addresses are section-relative and it cannot be run" |
| `ET_DYN` without `PT_INTERP` (shared library) | Load; warning "Shared library: cannot be run directly" |
| `ET_CORE` | "Core dumps are not supported" |
| `e_shoff == 0` or `e_shnum == 0` (no section headers) | Warning "No section headers"; fall back to program headers (`PT_LOAD` segments) as pseudo-sections so disassembly of the entry point still works |
| `e_shnum == 0` with `e_shoff != 0` (extended numbering) | Read the real count from section 0's `sh_size`; `e_shstrndx == 0xFFFF` means read it from section 0's `sh_link` |
| `e_shentsize != 64` | `InvalidBinaryException` |
| Section offset/size past end of file | Keep the section but mark it bad; `sectionBytes()` returns empty; add a warning |
| `SHT_NOBITS` (`.bss`) | `sectionBytes()` returns empty; never read file bytes for it |
| Name index outside the string table, or no NUL terminator | Name becomes `<bad-name@0x..>`; warning |
| Stripped (no `.symtab`) | Use `.dynsym`; if no functions remain, synthesize `_start` at `e_entry` and `sub_<hex>` at each direct `call` target found while disassembling `.text` (stretch); warning "Binary is stripped: function names are limited" |
| Symbols with size 0 | Size = distance to the next function, capped at the end of its section |
| Duplicate or aliased symbols at one address | Keep one: prefer `GLOBAL` over `WEAK` over `LOCAL`, then non-zero size, then the shortest name without a leading `_`; keep aliases in `Symbol.aliases()` |
| Symbols with `shndx == SHN_UNDEF` (imports) | Exclude from `functions()`; keep for name lookup |
| Address in no section | `resolve()` returns section `?`, function `?`, no source; never throws |
| Huge file (> 2 GB) | `InvalidBinaryException("File too large")` |

### 3.3 Source lines (`LineResolver`)

Interface `Optional<SourceLocation> lookup(long staticAddress)`.

- **Demo implementation `Addr2LineResolver` (allowed fallback):** runs `addr2line -e <bin> -f -C -i <hex>` with a 2-second timeout; cache results per address; output `??:0` or `??:?` means "no source". If `addr2line` is missing, return empty and log once.
- **Later implementation `DwarfLineResolver`:** parse `.debug_line` (DWARF 4 and 5) into a sorted address-to-line table. If `.debug_line` is absent, compressed (`SHF_COMPRESSED`) or uses an unsupported version, return empty and add a warning. Choose the resolver in one factory method.

**Gate 3:** unit tests compare header fields, section names/addresses/sizes and function addresses for every sample against `readelf -hSsW` output (parsed in the test). Every malformed file in `src/test/resources/elf/` (create them in the test by truncating and corrupting `hello`: cut at 10 bytes, cut at 100 bytes, wrong magic, `e_shoff` past EOF, `e_shstrndx` out of range, a section size of `0xFFFFFFFFFFFFFFFF`) produces `InvalidBinaryException` or a warning, never another exception type. A fuzz test flips 1,000 random bytes in `hello` (fixed seed) and asserts `load()` only ever throws `InvalidBinaryException` and finishes within 2 seconds each.

---

## Phase 4: M2 Architecture and Disassembly

### 4.1 JNA binding (`CapstoneLib`)

```java
interface CapstoneLib extends Library {
    int  cs_version(IntByReference major, IntByReference minor);
    int  cs_open(int arch, int mode, LongByReference handle);       // csh is size_t
    int  cs_option(long handle, int type, long value);
    long cs_disasm(long handle, byte[] code, long size, long address, long count, PointerByReference insn);
    void cs_free(Pointer insn, long count);
    int  cs_close(LongByReference handle);
    int  cs_errno(long handle);
    String cs_strerror(int code);
}
```

Constants: `CS_ARCH_X86 = 3`, `CS_MODE_64 = 8`, `CS_OPT_SYNTAX = 1`, `CS_OPT_SYNTAX_INTEL = 1`, `CS_OPT_SKIPDATA = 5`, `CS_OPT_ON = 3`.

**Read `cs_insn` fields from the raw `Pointer` by offset, using the numbers recorded in `docs/capstone-layout.txt`** (do not guess). Store the layout as a table keyed by Capstone major version (4 and 5). At startup, call `cs_version`; if the major version has no entry, throw `DisassemblerUnavailableException("Unsupported Capstone version X.Y")`.

### 4.2 `CapstoneDisassembler`

- One Capstone handle per `CapstoneDisassembler` instance. The instance is **not** thread-safe; document it and create one per worker task.
- Turn on Intel syntax and `SKIPDATA`, so undecodable bytes come back as `.byte` pseudo-instructions instead of stopping the decode early.
- If `cs_disasm` still returns fewer bytes than given, emit a `.byte 0x..` instruction for the next byte and continue from the byte after it. The loop must always make progress.
- Always call `cs_free` in a `finally` block. `close()` is idempotent.
- Empty input returns an empty list.
- **Branch target:** if the mnemonic starts with `j` or is `call`/`loop*`, and the operand string is exactly a hex immediate (`0x[0-9a-f]+`), set `branchTarget`. Indirect forms (`call rax`, `jmp qword ptr [rip + 0x2fe2]`) get no target.

### 4.3 `X86_64Backend`

`name()` "x86-64"; `elfMachine()` 62; registers `rax rbx rcx rdx rsi rdi rbp rsp r8 r9 r10 r11 r12 r13 r14 r15 rip eflags`; PC `rip`; SP `rsp`. `ArchRegistry` maps 62 to this backend and throws `UnsupportedArchException` naming the machine for anything else (183 "AArch64", 243 "RISC-V", 3 "x86 (32-bit)", 40 "ARM").

### 4.4 Failure handling

| Failure | Behaviour |
|---|---|
| `libcapstone.so` not found (`UnsatisfiedLinkError`) | Catch it in `newDisassembler()` and rethrow as `DisassemblerUnavailableException("Capstone library not found. Install it with: sudo apt install libcapstone-dev")` |
| `cs_open` returns non-zero | `DisassemblerUnavailableException` with `cs_strerror` text |
| Capstone unusable but `objdump` present | `ArchRegistry` may return the **allowed fallback** `ObjdumpDisassembler`, which runs `objdump -d -M intel --no-show-raw-insn --start-address --stop-address` with a 10-second timeout. The UI shows "Using objdump fallback" in the status bar |
| Both unavailable | The UI still loads the binary; the disassembly view shows the error text |

**Gate 4:** unit tests: `55` → `push rbp`; `c3` → `ret`; `48 89 e5` → `mov rbp, rsp`; `e8 00 00 00 00` at 0x1000 → `call 0x1005` with branchTarget 0x1005; `ff d0` → `call rax` with no target; `0f 0b` → `ud2`; bytes `ff ff ff` (invalid) produce `.byte` entries and the call returns; 0 bytes → empty list. Integration test: for each function in `samples/build/hello`, the instruction count and addresses match `objdump -d` output. A test opens and closes 1,000 disassemblers to check for leaks or crashes.

---

## Phase 5: M3 Debugger Adapter

### 5.1 Process

- Start `gdb --interpreter=mi3 --quiet --nx --nh` with `ProcessBuilder` (fall back to `mi2` if GDB rejects `mi3`). Merge nothing: read stdout and stderr on separate daemon threads.
- If the executable is not found (`IOException` from `start()`), throw `GdbNotFoundException("GDB not found. Install it with: sudo apt install gdb")`.
- Setup, in order, each checked for `^done`: `-gdb-set confirm off`, `-gdb-set pagination off`, `-gdb-set mi-async on` (without it GDB does not read `-exec-interrupt` or any other command while the program runs), `-gdb-set debuginfod enabled off` (an `^error` here is logged and ignored, since older GDBs lack the setting), `-gdb-set disable-randomization on`, `-gdb-set startup-with-shell on`, `-file-exec-and-symbols "<escaped path>"`, then `-exec-arguments <args> < /dev/null` (stdin from `/dev/null` by default, so programs that read input do not hang; see 5.5).
- Quote paths for MI: wrap in double quotes and escape `\` and `"`. Paths with spaces must work (test it).
- Quote program arguments for the shell, not MI: `-exec-arguments` passes its raw text to `/bin/sh` (startup-with-shell), so wrap each argument in single quotes and write a `'` inside it as `'\''`.
- Register a JVM shutdown hook and `close()` logic that sends `-gdb-exit`, waits 1 second, then `destroy()`, waits 1 second, then `destroyForcibly()`. No GDB or inferior process may outlive the app.

### 5.2 MI protocol

- Every command gets an increasing numeric token: `17-exec-next`. A `CompletableFuture` per token is completed by the matching `17^done` / `17^running` / `17^connected` / `17^error,msg="..."` / `17^exit`.
- Every command has a timeout (5 s default, 30 s for `-file-exec-and-symbols` on large files). On timeout, raise `DebuggerException("GDB did not respond to <command>")` and emit `Error(fatal=false)`.
- `^error` becomes `DebuggerException(msg)` with the GDB message unescaped.
- Async records: `*running`, `*stopped,...` → events; `=thread-group-exited,exit-code="..."` → note exit code; `~"..."` console text, `@"..."` target output, `&"..."` log → `Output` events (log only at debug level).
- **Any line that does not parse as an MI record is program output** (the debugged program shares GDB's stdout). Emit it as `Output`; never let it break the parser.
- `(gdb)` prompt lines are ignored.
- **MiParser:** recursive descent over `result = variable "=" value`, `value = const | tuple | list`, `const = C-string`, `tuple = "{}" | "{" result ("," result)* "}"`, `list = "[]" | "[" value|result ("," ...)* "]"`. C-string escapes: `\" \\ \n \t \r` and octal `\NNN`. Malformed records are logged and skipped, never thrown up to the reader loop.
- The reader thread catches every exception per line. On EOF (GDB died), complete all pending futures exceptionally, set state `DEAD`, and emit `Error("GDB exited unexpectedly", fatal=true)`.

### 5.3 Command mapping

| Method | MI command |
|---|---|
| `insertBreakpoint` | `-break-insert <loc>`; for addresses `-break-insert *0x<runtime>`; returns `bkpt.number` |
| `removeBreakpoint` | `-break-delete <id>` |
| `run` | `-exec-run` |
| `cont` / `stepOver` / `stepInto` / `stepInstruction` | `-exec-continue` / `-exec-next` / `-exec-step` / `-exec-step-instruction` |
| `interrupt` | `-exec-interrupt` (if no stop arrives within 2 s, send SIGINT to the GDB process) |
| `kill` | `-interpreter-exec console "kill"` |
| `readRegisters` | `-data-list-register-names` once (cache), then `-data-list-register-values --skip-unavailable x` filtered to the backend's `generalRegisters()` |
| `readMemory` | `-data-read-memory-bytes 0x<addr> <len>`; length capped at 64 KB |
| `backtrace` | `-stack-list-frames 0 <max-1>`; also `-stack-info-depth <max>` to tell the UI the list is truncated |
| `loadBase` | `-interpreter-exec console "info proc mappings"` after the first stop: the lowest start address whose path equals the binary's real path. Fallback: `-data-evaluate-expression &main` minus the static address of `main`. Cache per run; non-PIE → 0 |

### 5.4 State machine

`state()` guards every method. Calling a method in the wrong state throws `DebuggerException` with a friendly message (for example "The program is running; press Pause first"), and **does not send anything to GDB**.

| State | Allowed |
|---|---|
| NOT_STARTED | `start`, `close` |
| READY (file loaded, not running) | breakpoints, `run`, `close` |
| RUNNING | `interrupt`, `kill`, `close` |
| STOPPED | everything except `run` (offer restart = `kill` then `run`) |
| EXITED | breakpoints, `run` (restart), `close` |
| DEAD | `close` only; the UI offers "Restart debugger" |

### 5.5 Edge cases (each needs a test against a sample)

| Case | Required behaviour |
|---|---|
| Breakpoint location does not exist (`nosuchfunc`, `file.c:9999`) | `DebuggerException` with GDB's message; no state change |
| Run with no breakpoints | Program runs to exit; `Exited(code)` emitted; output captured |
| Program exits with a non-zero code | `Exited(OptionalInt.of(code))`; UI shows it |
| `crash_null` | `Stopped(SIGNAL, pc, "SIGSEGV", source)` |
| `divzero` / `abort` | SIGFPE / SIGABRT the same way |
| Continue after a fatal signal | Program terminates; `Exited` with empty code and the signal noted in Output |
| `stack_overflow` | Stops with SIGSEGV; `backtrace(200)` returns 200 frames quickly and reports truncation |
| `infinite_loop` | `interrupt()` produces `Stopped(INTERRUPTED, ...)` within 2 s |
| `reads_stdin` | Does not hang the app: with `/dev/null` stdin, `scanf` gets EOF. Optional: an "Program input" text field that writes to a temp file used as stdin on the next run |
| `args` | Arguments with spaces and quotes reach `argv` unchanged |
| Path containing spaces | Loads and runs |
| Binary not executable (`chmod -x`) | Clear error from `-exec-run`: "Permission denied: make the file executable (chmod +x)" |
| Shared library or `.o` | `run` is disabled in the UI; if called, `DebuggerException("This file cannot be run")` |
| `ptrace` blocked (`ptrace_scope` 3, or containers without `SYS_PTRACE`) | Detect GDB's "ptrace: Operation not permitted" and show: "The system does not allow debugging. Check /proc/sys/kernel/yama/ptrace_scope or container permissions" |
| GDB killed externally | `DEAD` state, fatal Error event, no hang, UI recovers |
| Very chatty program (1 MB of output) | Output events are batched (max 20 updates/second to the UI) and the Output pane keeps the last 10,000 lines |
| Two commands sent quickly | Serialized on a single-thread executor; replies matched by token |
| `close()` while running | Process tree is gone within 3 s |

**Gate 5:** unit tests for `MiParser` over recorded transcripts in `src/test/resources/mi/` (record them from real GDB runs of the samples; include escaped strings, nested tuples, lists of results, and garbage lines). Integration tests (`@Tag("integration")`) for every row in 5.5 that does not need the UI. No test may leave a `gdb` process running (`pgrep -f "gdb --interpreter"` is empty after the suite).

---

## Phase 6: M4 UI and Application Core

### 6.1 Window

- **Top toolbar:** Open, Run/Restart, Continue, Pause, Step Over, Step Into, Step Instruction, Stop. Keyboard: Ctrl+O, F5, F6 (pause), F10, F11, Shift+F11 (stepi), Shift+F5 (stop).
- **Left tabs:** Header, Sections, Functions (with a filter box), Warnings (count shown in the tab title).
- **Center:** disassembly `TableView` (address, bytes, mnemonic, operands, symbol/target). Breakpoint gutter (click to toggle), current-PC row highlighted. Disassembly is produced **per function on demand** and cached, never the whole binary at once.
- **Right:** Registers table (changed values highlighted after each stop), Call Stack list (click a frame to go to it).
- **Bottom tabs:** Source, Hex (memory at current address; file bytes when not running), Output, Crash.
- **Status bar:** session state, virtual address, file offset, runtime address (when running), `function+0xNN`, `file:line`.

### 6.2 Rules

- Every view listens only to `AppState.currentAddress` (and `session`). Clicks call `controller.goTo(staticAddress)`. Views never update each other.
- Buttons are enabled from `SessionState` bindings, so impossible actions cannot be clicked.
- Every background job is a `javafx.concurrent.Task` on one shared `ExecutorService` (daemon threads). The UI shows a progress indicator and disables Open while loading.
- One `Dialogs.showError(title, message, Throwable)` helper: short message, expandable details with the stack trace.
- Debug events are handled by the controller: on `Stopped`, set the load base (first stop), convert the PC with `AddressTranslator`, fetch registers and the backtrace on a background task, then update `AppState` on the UI thread in one `Platform.runLater`.

### 6.3 Edge cases

| Case | Required behaviour |
|---|---|
| Open fails (`InvalidBinaryException`) | Error dialog; the previously loaded binary stays loaded |
| Open a new file while debugging | Confirm "Stop the current debug session?"; on yes, `close()` the debugger first |
| Unsupported architecture | Structure tabs work; disassembly view shows the reason; Run disabled |
| GDB missing | Detected once at startup; debug buttons disabled with a tooltip and a status-bar message; static analysis still works |
| Capstone missing | Static tabs work; disassembly uses objdump fallback or shows the install hint |
| Source file not found at the DWARF path | Source tab shows "Source not available: <path>" and a "Locate file..." button; remember the chosen directory for the session |
| No debug info | Source tab shows "No debug information (build with -g)" |
| Stop inside libc or the dynamic loader (no symbol, no source) | Disassembly shows the address in a "no symbol" view of the surrounding bytes read from memory; status bar shows the library name from the mappings if known; Step Over still works |
| PC in a function not yet disassembled | Disassemble it on demand, then highlight |
| Window closed during a run | Debugger closed, executor shut down, app exits cleanly |
| No display / headless | `Launcher` catches the JavaFX startup failure and prints "No graphical display found. Run from a desktop session." |
| Huge binary | Functions list and disassembly are virtualized; opening a 100 MB binary does not freeze the UI |
| Exceptions in a listener | Caught by a default uncaught-exception handler that shows `showError` and logs; the app keeps running |

### 6.4 FR8 Save and load (after the demo slice works)

`File > Save Session` writes `~/.bade/sessions/<binary-name>-<sha256-prefix>.json`: binary path, SHA-256 of the binary, breakpoints (as `file:line` when known, else static address), bookmarks, last address. Write to a temp file then atomic-move. On load: if the binary is missing, ask to locate it; if the hash differs, warn "The binary has changed since this session was saved" and restore only `file:line` breakpoints; a corrupt JSON file shows an error and is left untouched. Write the JSON by hand (no extra library).

### 6.5 Allowed demo shortcut

`Addr2LineResolver` (3.3) and `ObjdumpDisassembler` (4.4) are the only production code allowed to run binutils. Both are chosen in one factory each, so they can be replaced without touching the UI.

**Gate 6:** `mvn javafx:run` starts with stubs (`-Dbade.stubs=true`) and with real modules. Manual checklist in `docs/manual-test.md` (write it), covering every row in 6.3. Unit tests for `AppController` using `StubDebugger` and a fake `ElfBinary`: stop events update state, PIE address conversion is correct, state guards block invalid actions.

---

## Phase 7: Integration and the demo slice

Build in this order and commit at each checkpoint. **If time runs out, the last passing checkpoint is the demo.**

1. **Checkpoint A:** open `samples/build/factorial`, see header, sections, functions; click `factorial`, see disassembly with call targets named.
2. **Checkpoint B:** breakpoint on `factorial`, Run, stop; registers and stack shown; step over, step into, step instruction; the highlight follows.
3. **Checkpoint C:** source line shown; open `crash_null`, Run, Crash tab shows SIGSEGV, faulting instruction, source line and backtrace; `infinite_loop` can be paused.
4. **Checkpoint D:** the same flow on `factorial_nopie` and `asm_hello` gives correct addresses.

**Gate 7:** `mvn verify -Pintegration` passes, and the demo script below runs twice in a row without restarting the app.

### Demo script

1. `make -C samples && mvn javafx:run`
2. Open `factorial`: header (x86-64, PIE, entry point), sections, functions. Click `factorial`.
3. Breakpoint on `factorial`, Run. Step a few times; the stack grows with each recursion.
4. Continue to exit; show the exit code and program output.
5. Open `crash_null`, Run; show the Crash tab.
6. Open `infinite_loop`, Run, Pause.
7. Try opening a text file to show the friendly error.

---

## Phase 8: Packaging and docs

- `mvn package` produces `target/bade-<version>.jar` (shaded, runnable with `java -jar` on a machine with JDK 17, GDB and libcapstone).
- `docs/user-guide.md`: prerequisites (the `apt install` lines), how to build the samples, how to run, every view explained, keyboard shortcuts, known limitations (x86-64 only; best with `-g -O0`; optimized or stripped binaries give less detail).
- `README.md`: one-paragraph summary, quick start, module owners (M1 Aryan Chahar, M2 Varad Thube, M3 Aryan Iyengar, M4 Shree Raja).

**Gate 8:** on a clean checkout, `scripts/check-env.sh && make -C samples && mvn verify -Pintegration && java -jar target/bade-*.jar` works.

---

## Appendix: when to stop and ask the user

- A required system package is missing (Gate 0).
- The Capstone layout printed in Phase 0 does not match version 4 or 5 patterns.
- GDB cannot debug at all on this machine (ptrace blocked).
- A gate still fails after several honest fix attempts. Report the failing command and its output.
- Any change to the interfaces in Phase 1.3 seems necessary.
