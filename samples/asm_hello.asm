; Hand-written assembly, no libc: write(1, msg, len) then exit(0).
global _start:function

section .text
_start:
    mov eax, 1              ; SYS_write
    mov edi, 1              ; stdout
    lea rsi, [rel msg]
    mov edx, len
    syscall
    mov eax, 60             ; SYS_exit
    xor edi, edi
    syscall

section .rodata
msg: db "Hello from assembly", 10
len equ $ - msg
