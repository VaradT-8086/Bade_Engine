# BADE: Binary Analysis and Debugging Environment

BADE is a desktop tool for looking inside Linux x86-64 programs. It reads an ELF file
directly (header, sections, symbols), disassembles each function with Capstone, and runs the
program under GDB so you can set breakpoints, step by line or by instruction, and watch
registers, the call stack, memory and source lines in one window. When the program crashes,
a Crash tab explains the signal and shows the faulting instruction and backtrace. It is
written in Java 17 with JavaFX; the interfaces are architecture-neutral, and x86-64 is the
backend that ships.

## Demo

![BADE walkthrough: ELF header, disassembly, breakpoints, stepping through recursion, crash analysis](docs/images/bade-demo.gif)

*An 18-second walkthrough recorded from the real window by `mvn verify -Pdemo`.
[Download the MP4](docs/images/bade-demo.mp4).*

## Screenshots

| | |
|:---:|:---:|
| ![ELF header view](docs/images/elf-header.png) | ![Function disassembly](docs/images/disassembly.png) |
| **ELF header:** type, machine, entry point, PIE, section and function counts | **Disassembly:** Capstone output with bytes, operands and resolved call targets |
| ![Paused at a breakpoint](docs/images/breakpoint.png) | ![Call stack during recursion](docs/images/recursion-stack.png) |
| **Breakpoints:** paused in `factorial`, with registers, call stack and source line in sync | **Stepping:** recursion three frames deep, with changed registers highlighted in red |
| ![Crash tab after SIGSEGV](docs/images/crash-analysis.png) | ![Debugging hand-written assembly](docs/images/assembly-debugging.png) |
| **Crash analysis:** SIGSEGV explained, with the faulting instruction and backtrace | **Assembly:** a non-PIE NASM program stepped instruction by instruction |

## Quick start

```sh
sudo apt install openjdk-17-jdk maven gdb build-essential libcapstone-dev binutils nasm
scripts/check-env.sh             # checks every prerequisite
make -C samples                  # sample programs in samples/build/
mvn javafx:run                   # run from source
```

Or build the runnable JAR:

```sh
mvn package
java -jar target/bade-*.jar samples/build/factorial
```

Then: click `factorial` in Functions, click the gutter to set a breakpoint, press F5, and
step with F10 / F11. See [docs/user-guide.md](docs/user-guide.md) for every view, the
keyboard shortcuts and the known limitations.

## Tests

| Command | Runs |
|---|---|
| `mvn test` | unit tests |
| `mvn verify -Pintegration` | unit tests plus tests against GDB, binutils and the samples (run `make -C samples` first) |
| `mvn verify -Pdemo` | drives the real window through the demo script twice (needs a desktop; screenshots in `target/demo-shots/`) |

## Layout

| Package | Module |
|---|---|
| `edu.mitwpu.bade.binary` | M1: ELF parsing, symbols, address resolution, source lines |
| `edu.mitwpu.bade.arch`, `arch.x86` | M2: architecture interfaces, Capstone (JNA) and objdump disassemblers |
| `edu.mitwpu.bade.debug` | M3: GDB/MI debugger adapter |
| `edu.mitwpu.bade.app`, `ui` | M4: application core and JavaFX UI |

Build plan and rules: [BUILD_WORKFLOW.md](BUILD_WORKFLOW.md). Manual checks:
[docs/manual-test.md](docs/manual-test.md).


