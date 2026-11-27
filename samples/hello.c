/* Prints a greeting and calls one helper. Basic load, disassembly, breakpoints. */
#include <stdio.h>

int helper(int x) {
    return x * 2 + 1;
}

int main(void) {
    printf("Hello, BADE!\n");
    int r = helper(20);
    printf("helper(20) = %d\n", r);
    return 0;
}
