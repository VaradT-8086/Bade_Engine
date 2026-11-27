#!/usr/bin/env bash
# Checks that every tool needed to build and test BADE is installed.
# Reports every item (no set -e) and exits non-zero if a required item is missing.
set -u
cd "$(dirname "$0")/.." || exit 2

FAIL=0
ok()      { printf '  %-22s OK       %s\n' "$1" "$2"; }
missing() { printf '  %-22s MISSING  %s\n' "$1" "$2"; FAIL=1; }
warn()    { printf '  %-22s WARN     %s\n' "$1" "$2"; }
have()    { command -v "$1" >/dev/null 2>&1; }

echo "BADE environment check"

# JDK 17+
if have java; then
    jv=$(java -version 2>&1 | head -n1 | sed -E 's/.*version "([^"]+)".*/\1/')
    major=${jv%%.*}
    if [ "$major" = "1" ]; then major=$(echo "$jv" | cut -d. -f2); fi
    if [[ "$major" =~ ^[0-9]+$ ]] && [ "$major" -ge 17 ]; then
        ok "JDK 17+" "java $jv"
    else
        missing "JDK 17+" "found java $jv; sudo apt install openjdk-17-jdk"
    fi
else
    missing "JDK 17+" "sudo apt install openjdk-17-jdk"
fi

# Maven
if have mvn && mvn -v >/dev/null 2>&1; then
    ok "Maven" "$(mvn -v 2>/dev/null | head -n1 | sed -E 's/\x1b\[[0-9;]*m//g')"
else
    missing "Maven" "sudo apt install maven"
fi

# GDB 9+
if have gdb; then
    gv=$(gdb --version | head -n1 | grep -oE '[0-9]+\.[0-9]+' | head -n1)
    gmaj=${gv%%.*}
    if [[ "$gmaj" =~ ^[0-9]+$ ]] && [ "$gmaj" -ge 9 ]; then
        ok "GDB 9+ (MI3)" "gdb $gv"
    else
        missing "GDB 9+ (MI3)" "found gdb ${gv:-unknown}; sudo apt install gdb"
    fi
else
    missing "GDB 9+ (MI3)" "sudo apt install gdb"
fi

# GCC + make
if have gcc && have make; then
    ok "GCC + make" "$(gcc --version | head -n1); $(make --version | head -n1)"
else
    missing "GCC + make" "sudo apt install build-essential"
fi

# Capstone library
CAP_LIB=0
if ldconfig -p 2>/dev/null | grep -q libcapstone; then
    ok "Capstone library" "$(ldconfig -p | grep libcapstone | head -n1 | awk '{print $NF}')"
    CAP_LIB=1
else
    missing "Capstone library" "sudo apt install libcapstone-dev"
fi

# Capstone headers
CAP_HDR=0
if [ -f /usr/include/capstone/capstone.h ]; then
    ok "Capstone headers" "/usr/include/capstone/capstone.h"
    CAP_HDR=1
else
    missing "Capstone headers" "sudo apt install libcapstone-dev"
fi

# binutils (test oracles)
bmiss=""
for t in readelf objdump addr2line; do have "$t" || bmiss="$bmiss $t"; done
if [ -z "$bmiss" ]; then
    ok "binutils" "readelf objdump addr2line"
else
    missing "binutils" "missing:$bmiss; sudo apt install binutils"
fi

# NASM (optional)
if have nasm; then
    ok "NASM (optional)" "$(nasm -v)"
else
    warn "NASM (optional)" "asm sample will be skipped; sudo apt install nasm"
fi

# Display
if [ -n "${DISPLAY:-}" ] || [ -n "${WAYLAND_DISPLAY:-}" ]; then
    ok "Display" "DISPLAY=${DISPLAY:-} WAYLAND_DISPLAY=${WAYLAND_DISPLAY:-}"
else
    warn "Display" "no DISPLAY or WAYLAND_DISPLAY; the UI needs a desktop session"
fi

# ptrace
PS_FILE=/proc/sys/kernel/yama/ptrace_scope
if [ -r "$PS_FILE" ]; then
    ps=$(cat "$PS_FILE")
    if [ "$ps" = "3" ]; then
        warn "ptrace" "ptrace_scope=3 blocks debugging entirely"
    else
        ok "ptrace" "ptrace_scope=$ps"
    fi
else
    ok "ptrace" "no Yama ptrace_scope (not restricted)"
fi

# Capstone layout
echo
echo "Capstone cs_insn layout"
if have gcc && [ "$CAP_LIB" = 1 ] && [ "$CAP_HDR" = 1 ]; then
    mkdir -p build
    if gcc scripts/capstone-layout.c -lcapstone -o build/capstone-layout 2>build/capstone-layout.err \
        && ./build/capstone-layout; then
        :
    else
        cat build/capstone-layout.err 2>/dev/null
        missing "Capstone layout" "could not compile or run scripts/capstone-layout.c"
    fi
else
    missing "Capstone layout" "needs gcc, libcapstone and its headers"
fi

echo
if [ "$FAIL" = 0 ]; then echo "All required tools present."; else echo "Some required tools are missing (see above)."; fi
exit "$FAIL"
