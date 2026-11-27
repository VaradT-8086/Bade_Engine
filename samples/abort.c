/* Calls abort(): SIGABRT. */
#include <stdio.h>
#include <stdlib.h>

int main(void) {
    printf("About to call abort()\n");
    fflush(stdout);
    abort();
}
