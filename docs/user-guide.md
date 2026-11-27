# BADE user guide

BADE (Binary Analysis and Debugging Environment) opens a Linux x86-64 ELF file, shows its
structure and disassembly, and debugs it under GDB: breakpoints, stepping, registers, the
call stack, memory, source lines and crash reports, all in one window.

## 1. Prerequisites

Ubuntu 22.04 or newer (or another x86-64 Linux with the same packages), in a desktop session.

```sh
sudo apt install openjdk-17-jdk maven gdb build-essential libcapstone-dev binutils
sudo apt install nasm        # optional: only for the asm_hello sample
```

| Package | Why |
|---|---|
| `openjdk-17-jdk` | Java 17 or newer runs BADE |
| `maven` | builds BADE |
| `gdb` | runs and debugs the program (version 9 or newer) |
| `build-essential` | `gcc` and `make` for the sample programs |
| `libcapstone-dev` | the disassembler library (Capstone 4 or 5) |
| `binutils` | `objdump` and `addr2line`: source lines, and a fallback disassembler if Capstone is missing |

Check everything at once:

```sh
scripts/check-env.sh
```

It prints `OK` or `MISSING` with the install command for each item and exits non-zero if
something required is missing. It also warns when `/proc/sys/kernel/yama/ptrace_scope` is 3,
which blocks all debugging on the machine.

## 2. Build the samples

```sh
make -C samples          # builds into samples/build/ (idempotent)
make -C samples clean    # removes samples/build/
```

| Sample | Shows |
|---|---|
| `hello` | basic load, disassembly, breakpoints |
| `factorial` | recursion: stepping and a growing call stack |
| `factorial_nopie` | a non-PIE binary: static and runtime addresses are equal |
| `crash_null`, `divzero`, `abort` | SIGSEGV, SIGFPE, SIGABRT and the Crash tab |
| `stack_overflow` | a very deep backtrace |
| `infinite_loop` | Pause |
| `reads_stdin` | a program that reads input (see the Input tab) |
| `args` | program arguments |
| `hello_stripped`, `hello_O2` | stripped and optimized code |
| `asm_hello` | hand-written assembly, no libc (needs NASM) |
| `lib.so`, `hello.o` | a shared library and an object file: viewable, not runnable |

## 3. Run BADE

From the source tree:

```sh
mvn javafx:run
```

Or build the runnable JAR once and start it anywhere (JDK 17, GDB and libcapstone must be
installed on that machine):

```sh
mvn package
java -jar target/bade-*.jar                      # empty window
java -jar target/bade-*.jar samples/build/hello  # open a file at startup
```

Options (add to either command as `-D...`):

| Option | Effect |
|---|---|
| `-Dbade.stubs=true` | fixed demo data instead of real files and GDB (for UI work) |
| `-Dbade.capstone=off` | use the `objdump` fallback disassembler |
| `-Dbade.capstone.lib=<name or path>` | load Capstone from a different library file |

Logs go to `~/.bade/logs/bade.log`. If there is no display, BADE prints
"No graphical display found. Run from a desktop session." and exits.

## 4. The window

```
+--------------------------------------------------------------------------+
| File Debug Go Help                                                       |
| [Open] [Run] [Continue] [Pause] [Step Over] [Step Into] [Step Instr]     |
|        [Step Out] [Stop]   Args: [............]  [Breakpoint...]         |
+-------------+------------------------------------+-----------------------+
| Header      |  Disassembly                       |  Registers            |
| Sections    |                                    |                       |
| Functions   |                                    +-----------------------+
| Warnings    |                                    |  Call Stack           |
+-------------+------------------------------------+-----------------------+
| Source | Hex | Output | Input | Crash                                    |
+--------------------------------------------------------------------------+
| state | VA | file offset | runtime address | function+0xNN | file:line   |
+--------------------------------------------------------------------------+
```

Every view follows one *current address*. Clicking a function, an instruction, a section, a
call stack frame or a branch target moves it, and the other views follow. Addresses shown
are always **static** addresses (the addresses in the file); while the program runs, the
status bar also shows the matching runtime address.

### Toolbar

Buttons are enabled only when the action makes sense: Run when a runnable file is open,
the step buttons only while paused, Pause only while running. If GDB is missing or the file
cannot run (a shared library, an object file, another architecture), the debug buttons stay
disabled; hover over them to see why.

- **Open**: an ELF file. If a debug session is active you are asked to stop it first. If the
  file cannot be opened (not ELF, 32-bit, truncated...), a dialog explains why and the
  previous file stays open.
- **Run / Restart**: starts the program under GDB. While paused or running it restarts the
  program, keeping your breakpoints.
- **Continue, Pause, Step Over, Step Into, Step Instr** (one machine instruction), **Stop**
  (kill the program).
- **Step Out**: runs until the current function returns, then pauses in the caller, just
  after the call (GDB's `finish`). The return value is in `rax`. It works from inside library
  code too: paused in `puts`, one Step Out returns to the line in `main` that called it. A
  breakpoint hit before the function returns stops there first, so remove a breakpoint inside
  a recursive function before stepping out of it. In the outermost function (`main`) there is
  no caller to return to: the status bar says "Already in the outermost function; use
  Continue" and the program stays paused.
- **Args**: program arguments for the next Run. Quote arguments with spaces:
  `one "two words" "it's"`.
- **Breakpoint...**: add a breakpoint by function name, `file:line` or address.

### Left tabs

- **Header**: file type (executable, PIE, shared library, object), machine, entry point,
  class, endianness, section and function counts, whether there is debug information, and
  which disassembler is in use.
- **Sections**: every section with address, file offset, size and flags. Click one to go to it.
- **Functions**: every function, sorted by address, with a filter box (name or address).
  Click to disassemble it. Right-click to set a breakpoint.
- **Warnings (n)**: problems found while reading the file that did not stop it from loading,
  for example "Binary is stripped: function names are limited".

### Disassembly

Address, bytes, mnemonic, operands and the named target of jumps and calls (for example
`factorial`, `printf@plt` or `main+0x26`). Each function is disassembled when you first
visit it.

- Click the narrow **gutter** on the left of a row to set or clear a breakpoint (a red dot).
  F9 does the same for the selected row.
- Double-click (or Enter on) a jump or call to follow it.
- While paused, the current instruction (the PC) is highlighted.
- If the program stops outside the file (inside libc or the dynamic loader), the view shows
  the instructions around the PC read from memory, titled with the library name.

### Registers and Call Stack

While paused, **Registers** lists the general registers in hex and decimal; values that
changed since the last stop are shown in red. **Call Stack** lists the frames, innermost
first, with function, address and source line; click a frame to go to it. Very deep stacks
are cut at 200 frames, and the view says so.

### Bottom tabs

- **Source**: the source file around the current address, with the line highlighted. If the
  file is not at the path recorded in the debug information, click **Locate file...** and
  pick the folder that has it; BADE remembers the folder until you close it. Without debug
  information it says "No debug information (build with -g)".
- **Hex**: bytes at the current address: process memory while paused, file bytes otherwise.
- **Output**: what the program prints, plus GDB's messages and the exit code. It keeps the last
  10,000 lines. Right-click to copy or clear.
- **Input**: text the program reads as its standard input on the next Run. Leave it empty
  and the program gets end-of-file (`/dev/null`), so programs that read input never hang.
- **Crash**: when the program stops on a signal (SIGSEGV, SIGFPE, SIGABRT...), this tab opens
  by itself with the signal explained, the faulting instruction, the source line and the
  backtrace.

### Status bar

Session state (Not running, Running, Paused, Exited), the current static address (VA), its
file offset, the runtime address while debugging, `function+0xNN`, `file:line`, and the
latest message on the right.

### Sessions

**File > Save Session** (Ctrl+S) stores the breakpoints, bookmarks and the current address in
`~/.bade/sessions/`. **File > Load Session...** restores them. If the binary has changed
since the session was saved, you are warned and only `file:line` breakpoints are restored.

## 5. Keyboard shortcuts

| Key | Action |
|---|---|
| Ctrl+O | Open |
| F5 | Run / Restart |
| Shift+F5 | Stop |
| F6 | Pause |
| F8 | Continue |
| F10 | Step Over |
| F11 | Step Into |
| Shift+F11 | Step Instruction |
| Shift+F8 | Step Out |
| F9 | Toggle breakpoint on the selected instruction |
| Ctrl+B | Add breakpoint... |
| Ctrl+G | Go to address... |
| Ctrl+P | Go to PC |
| Ctrl+D | Toggle bookmark |
| Ctrl+S | Save session |
| Ctrl+Q | Exit |

## 6. A first session

1. `make -C samples && mvn javafx:run`
2. Ctrl+O, open `samples/build/factorial`. The Header tab shows x86-64, PIE, the entry point.
3. Functions tab: click `factorial`. Click the gutter of its first row.
4. F5. The program stops at `factorial`; registers and the call stack fill in.
5. F10, F11, Shift+F11 to step; F8 to continue. Each time the breakpoint is hit again the call
   stack has one more `factorial` frame. To leave a call, remove the breakpoint and press
   Shift+F8 (Step Out): the program pauses in the caller with the result in `rax`.
6. Click the red dot to remove the breakpoint and press F8: the Output tab shows
   `factorial(6) = 720` and `[Program exited with code 0]`.
7. Open `crash_null` and press F5: the Crash tab explains the SIGSEGV.
8. Open `infinite_loop`, press F5, then F6 to pause it.

## 7. Known limitations

- **x86-64 Linux ELF only.** Files for other machines (AArch64, RISC-V, 32-bit x86, ARM) open
  and show their header, sections and symbols, but cannot be disassembled or run.
  32-bit, big-endian ELF files and core dumps are not supported.
- **Best with `-g -O0`.** Optimized code (`-O2`) steps in a surprising order and loses
  variables; without `-g` there are no source lines.
- **Stripped binaries** have few function names. BADE uses `.dynsym` and names `_start`;
  PLT stubs are named (`printf@plt`), `.plt.got` stubs are not.
- **Shared libraries and object files** can be inspected but not run. In an object file the
  addresses are relative to each section.
- **Program input** is a file given to the program before it starts; you cannot type into a
  program while it runs.
- Source lines come from `addr2line` (part of binutils).
- The program always runs under GDB, never directly. If the system blocks debugging
  (`ptrace_scope` 3, or a container without `SYS_PTRACE`), BADE says so and only the static
  views work.

## 8. Troubleshooting

| Message | Fix |
|---|---|
| "GDB not found. Install it with: sudo apt install gdb" | install GDB; static analysis works meanwhile |
| "Capstone library not found..." / "Using objdump fallback" | `sudo apt install libcapstone-dev` |
| "The system does not allow debugging..." | `echo 1 \| sudo tee /proc/sys/kernel/yama/ptrace_scope`, or run the container with `--cap-add=SYS_PTRACE` |
| "Permission denied: make the file executable (chmod +x)" | `chmod +x <file>` |
| "No graphical display found" | run from a desktop session, not plain SSH |
| "Debugger stopped" | GDB exited; press Run (or Debug > Restart Debugger) to start a new one |

For developers: `mvn test` runs the unit tests, `mvn verify -Pintegration` adds the tests that
use GDB and the samples, and `mvn verify -Pdemo` drives the real window through the demo
(it opens on your desktop and saves screenshots in `target/demo-shots/`).
