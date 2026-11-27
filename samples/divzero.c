/* Integer divide by zero: SIGFPE. volatile stops the compiler folding it. */
#include <stdio.h>

int divide(int a, int b) {
    return a / b;
}

int main(void) {
    volatile int zero = 0;
    printf("About to divide by zero\n");
    fflush(stdout);
    int r = divide(10, zero);
    printf("result = %d\n", r);
    return 0;
}
