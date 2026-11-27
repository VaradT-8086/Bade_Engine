# Manual test checklist (Phase 6)

Run these by hand before a demo. Build first: `make -C samples && mvn -q compile`.

Start the app with real modules: `mvn javafx:run`
Start it with stub modules (no GDB, fixed data): `mvn javafx:run -Dbade.stubs=true`
Force the objdump fallback: `mvn javafx:run -Dbade.capstone=off`

Each row lists what to do and what you should see. Tick the box when it passes.

## Startup

- [ ] **Starts with stubs.** `mvn javafx:run -Dbade.stubs=true`. The window opens and the status bar says "Running with stub modules". Open `samples/build/hello` and press F5. The program "stops" at a fixed address with registers and a three-frame stack. F8 prints "Hello from the stub debugger" and "[Program exited with code 0]" in Output.
- [ ] **Starts with real modules.** `mvn javafx:run`. The window opens with no message about GDB.

## 6.3 edge cases

| # | Case | How to test | Expected |
|---|---|---|---|
| 1 | Open fails | File > Open `samples/Makefile`, then a directory, then any `.exe` (PE) file if you have one | Error dialog with a short message ("Not an ELF file", "This is a Windows PE file ..."). Details expands to a stack trace. The file that was open before stays open, with every tab unchanged |
| 2 | Open a new file while debugging | Open `factorial`, set a breakpoint on `factorial`, F5, then Ctrl+O and pick `hello` | A "Stop the current debug session?" dialog. **No** keeps the session. **Yes** stops it (no `gdb` left in `pgrep -af gdb`) and opens `hello` |
| 3 | Unsupported architecture | Open an AArch64 ELF (for example `aarch64-linux-gnu-gcc -g samples/hello.c -o /tmp/hello-arm`, or any ARM64 binary) | Header, Sections, Functions and Warnings work. Disassembly says "Disassembly not available for AArch64". Run and the other debug buttons are disabled; their tooltip gives the reason |
| 4 | GDB missing | Hide GDB: `sudo mv /usr/bin/gdb /usr/bin/gdb.hidden`, then `mvn javafx:run` and open `hello`. Restore with `sudo mv /usr/bin/gdb.hidden /usr/bin/gdb` | Status bar: "Debugging disabled: GDB not found. Install it with: sudo apt install gdb". Debug buttons disabled; hovering over them shows the same reason. Opening files and disassembly still work |
| 5 | Capstone missing | `mvn javafx:run -Dbade.capstone=off` (or run without libcapstone installed) and open `hello` | With objdump: disassembly works and the status bar shows "Using objdump fallback (...)". Without objdump either: the disassembly view shows the install hint; the other tabs work |
| 6 | Source not found at the DWARF path | `cp samples/build/factorial /tmp/f && mv samples/factorial.c /tmp/`; open `/tmp/f`, go to `factorial` (restore the file afterwards) | Source tab: "Source not available: /home/.../samples/factorial.c" and a **Locate file...** button. Pick `/tmp`: the source appears. Go to `main`: it still shows (the folder is remembered for the app session) |
| 7 | No debug info | Open `samples/build/hello_stripped` | Source tab: "No debug information (build with -g)" |
| 8 | Stop inside libc / the loader | Open `hello`, Ctrl+B `puts`, F5 | The disassembly title reads "No symbol: memory at runtime 0x7ffff... in /usr/lib/x86_64-linux-gnu/libc.so.6" with instructions decoded from memory and the PC row highlighted. The status bar shows the runtime address and the library. Call stack: frame #0 "[outside the binary]", #1 `main`. F10 (Step Over) works and stays paused |
| 9 | PC in a function not yet disassembled | Open `factorial`, leave `main` selected, set a breakpoint with Ctrl+B `factorial`, F5 | The view switches to `factorial` (disassembled on demand) with the PC row highlighted |
| 10 | Window closed during a run | Open `infinite_loop`, F5, then close the window | The app exits at once; afterwards `pgrep -af "gdb --interpreter"` and `pgrep infinite_loop` print nothing |
| 11 | No display / headless | `env -u DISPLAY -u WAYLAND_DISPLAY mvn -q javafx:run` (or over plain SSH) | Prints "No graphical display found. Run from a desktop session." and exits; no stack trace |
| 12 | Huge binary | Open `/usr/lib/x86_64-linux-gnu/libLLVM*.so*` (over 100 MB) | The busy indicator spins for a moment; the window stays responsive (you can move it or switch tabs). The Functions list scrolls smoothly and the filter works. Clicking a function disassembles only that function |
| 13 | Exception in a listener | Not reachable on purpose. To check the handler, temporarily add `state.binary.addListener((o,a,b) -> { throw new RuntimeException("test"); });` to `MainWindow.show()` and open a file | An "Unexpected error" dialog with details; the log has the trace; the app keeps working. Remove the line afterwards |

## Demo slice checks (Phase 7)

These checkpoints and the demo script (twice, in one app instance) are automated:
`make -C samples && mvn verify -Pdemo` opens the real window on your desktop, presses its
buttons, and saves screenshots to `target/demo-shots/`. Leave the window alone while it runs.
The list below is for checking by hand.

- [ ] **A.** Open `factorial`. Header: x86-64, PIE yes, entry point. Functions: click `factorial`. Call instructions name their targets (`factorial`).
- [ ] **B.** Click the gutter on the first `factorial` row (red dot). F5: paused, row highlighted, registers and stack filled. F10, F11, Shift+F11: the highlight follows, changed registers turn red. F8 several times: the stack grows by one `factorial` frame each time.
- [ ] **C.** Source tab shows `factorial.c` with the line highlighted. Open `crash_null`, F5: the Crash tab opens with SIGSEGV, the faulting `mov dword ptr [rax], 0x2a`, `crash_null.c:5` and the backtrace. Open `infinite_loop`, F5, F6: paused within 2 seconds.
- [ ] **D.** Repeat B on `factorial_nopie` (status bar: runtime address equals VA) and on `asm_hello` (Ctrl+B `_start`).

## Other things worth a look

- [ ] **Arguments.** Open `args`, type `one "two words" "it's"` in Args, F5. Output shows `argv[1]=[one]`, `argv[2]=[two words]`, `argv[3]=[it's]`.
- [ ] **Program reading stdin.** Open `reads_stdin`, F5: it does not hang (stdin is /dev/null) and exits.
- [ ] **Program input.** Open `reads_stdin`, type `42` in the bottom **Input** tab, F5: Output shows "You entered 42" and exit code 0. Clear the Input tab, F5 again: "No input (EOF)", exit code 2.
- [ ] **Deep stack.** Open `stack_overflow`, F5: Crash tab shows SIGSEGV; Call Stack shows 200 frames and "Showing the first 200 frames; the stack is deeper".
- [ ] **Chatty output.** A program printing 1 MB keeps the UI responsive; the Output pane holds the last 10,000 lines.
- [ ] **Shared library / object file.** Open `lib.so` and `hello.o`: the status bar explains why it cannot run; debug buttons disabled.
- [ ] **GDB dies.** While paused, `pkill -9 -f "gdb --interpreter"`: a "Debugger stopped" dialog appears, the session shows "Debugger stopped", and F5 starts a fresh debugger.
- [ ] **Sessions (FR8).** Set two breakpoints and a bookmark (Ctrl+D), File > Save Session. Restart the app, File > Load Session: the file opens with breakpoints and bookmark restored. Rebuild the binary (`touch samples/factorial.c && make -C samples`), load again: a "binary has changed" warning, and only file:line breakpoints come back. A hand-corrupted session file shows an error and is not modified.
- [ ] **Step Out.** Open `factorial`, set a breakpoint on `factorial`, F5. Remove the breakpoint (click the red dot), then Shift+F8 (or the **Step Out** button): paused in `main` on line 12, Call Stack has only `main`, and `rax` is `0x2d0` (720). Shift+F8 again: the status bar says "Already in the outermost function; use Continue", no dialog, still paused; F10 and F8 still work. Open `infinite_loop`, Ctrl+B `puts`, F5: paused inside `puts` (libc). Shift+F8: paused in `main` (`infinite_loop.c`). Step Out is disabled while running and after exit.
- [ ] **Keyboard.** Ctrl+O, F5, F6, F8, F10, F11, Shift+F11, Shift+F8, Shift+F5, F9 (on a selected row), Ctrl+B, Ctrl+G, Ctrl+P, Ctrl+D, Ctrl+S all work, including while the Args field has focus.
