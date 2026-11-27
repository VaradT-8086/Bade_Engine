/* Recursive factorial(6). Stepping and stack depth. */
#include <stdio.h>

long factorial(int n) {
    if (n <= 1) {
        return 1;
    }
    return n * factorial(n - 1);
}

int main(void) {
    long r = factorial(6);
    printf("factorial(6) = %ld\n", r);
    return 0;
}
