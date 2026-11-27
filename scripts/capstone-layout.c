/* Prints the cs_insn struct layout of the installed Capstone library.
 * Build: gcc scripts/capstone-layout.c -lcapstone -o build/capstone-layout */
#include <stdio.h>
#include <stddef.h>
#include <capstone/capstone.h>

int main(void) {
    int major = 0, minor = 0;
    cs_version(&major, &minor);
    printf("cs_version_major=%d\n", major);
    printf("cs_version_minor=%d\n", minor);
    printf("sizeof_cs_insn=%zu\n", sizeof(cs_insn));
    printf("offset_id=%zu\n", offsetof(cs_insn, id));
    printf("offset_address=%zu\n", offsetof(cs_insn, address));
    printf("offset_size=%zu\n", offsetof(cs_insn, size));
    printf("offset_bytes=%zu\n", offsetof(cs_insn, bytes));
    printf("offset_mnemonic=%zu\n", offsetof(cs_insn, mnemonic));
    printf("offset_op_str=%zu\n", offsetof(cs_insn, op_str));
    printf("sizeof_bytes=%zu\n", sizeof(((cs_insn *)0)->bytes));
    printf("sizeof_mnemonic=%zu\n", sizeof(((cs_insn *)0)->mnemonic));
    printf("sizeof_op_str=%zu\n", sizeof(((cs_insn *)0)->op_str));
    return 0;
}
