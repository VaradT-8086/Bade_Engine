/* Unbounded recursion: SIGSEGV with a very deep backtrace. */
#include <stdio.h>

int recurse(int depth) {
    volatile char pad[64];
    pad[0] = (char)depth;
    return recurse(depth + 1) + pad[0];
}

int main(void) {
    printf("Recursing forever\n");
    fflush(stdout);
    return recurse(0);
}
