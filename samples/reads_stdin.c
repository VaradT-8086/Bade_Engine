/* Reads a number with scanf. With /dev/null as stdin it gets EOF and exits. */
#include <stdio.h>

int main(void) {
    int n = 0;
    printf("Enter a number: ");
    fflush(stdout);
    int got = scanf("%d", &n);
    if (got == EOF) {
        printf("\nNo input (EOF)\n");
        return 2;
    }
    if (got != 1) {
        printf("\nNot a number\n");
        return 1;
    }
    printf("You entered %d\n", n);
    return 0;
}
