# Builds every BADE sample into build/. Idempotent; `make clean` removes build/.
CC      ?= gcc
CFLAGS  := -g -O0 -Wall
OUT     := build
NASM    := $(shell command -v nasm 2>/dev/null)

C_PROGS := hello factorial crash_null divzero abort stack_overflow \
           infinite_loop reads_stdin args
TARGETS := $(addprefix $(OUT)/,$(C_PROGS) factorial_nopie hello_stripped hello_O2 lib.so hello.o)

ifneq ($(NASM),)
TARGETS += $(OUT)/asm_hello
endif

.PHONY: all clean
all: $(TARGETS)
ifeq ($(NASM),)
	@echo "WARNING: nasm not found; skipping asm_hello (sudo apt install nasm)"
endif

$(OUT):
	mkdir -p $@

$(OUT)/%: %.c | $(OUT)
	$(CC) $(CFLAGS) -o $@ $<

# Unbounded recursion is the point of this sample.
$(OUT)/stack_overflow: stack_overflow.c | $(OUT)
	$(CC) $(CFLAGS) -Wno-infinite-recursion -o $@ $<

$(OUT)/factorial_nopie: factorial.c | $(OUT)
	$(CC) $(CFLAGS) -no-pie -o $@ $<

$(OUT)/hello_stripped: $(OUT)/hello
	strip -o $@ $<

$(OUT)/hello_O2: hello.c | $(OUT)
	$(CC) -g -O2 -Wall -o $@ $<

$(OUT)/lib.so: lib.c | $(OUT)
	$(CC) $(CFLAGS) -shared -fPIC -o $@ $<

$(OUT)/hello.o: hello.c | $(OUT)
	$(CC) $(CFLAGS) -c -o $@ $<

$(OUT)/asm_hello.o: asm_hello.asm | $(OUT)
	$(NASM) -f elf64 -g -F dwarf -o $@ $<

$(OUT)/asm_hello: $(OUT)/asm_hello.o
	ld -o $@ $<

clean:
	rm -rf $(OUT)
