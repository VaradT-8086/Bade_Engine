/* Loops forever, for testing Pause/interrupt. */
#include <stdio.h>

volatile unsigned long counter;

int main(void) {
    printf("Looping forever\n");
    fflush(stdout);
    for (;;) {
        counter++;
    }
}
