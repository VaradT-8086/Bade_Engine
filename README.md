# BADE: Binary Analysis and Debugging Environment

BADE is a desktop tool for looking inside Linux x86-64 programs. It reads an ELF file
directly (header, sections, symbols), disassembles each function with Capstone, and runs the
program under GDB so you can set breakpoints, step by line or by instruction, and watch
registers, the call stack, memory and source lines in one window. When the program crashes,
a Crash tab explains the signal and shows the faulting instruction and backtrace. It is
written in Java 17 with JavaFX; the interfaces are architecture-neutral, and x86-64 is the
backend that ships.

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

## Module owners

| Module | Owner |
|---|---|
| M1 Binary Analysis Engine | Aryan Chahar |
| M2 Architecture and Disassembly | Varad Thube |
| M3 Debugger Adapter | Aryan Iyengar |
| M4 UI and Application Core | Shree Raja |
