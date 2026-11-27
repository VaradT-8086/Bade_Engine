/* Writes through a NULL pointer: SIGSEGV. */
#include <stdio.h>

void crash(volatile int *p) {
    *p = 42;
}

int main(void) {
    printf("About to write through NULL\n");
    fflush(stdout);
    crash(NULL);
    return 0;
}
