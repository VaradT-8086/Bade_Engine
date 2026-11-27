/* Built as lib.so: an ET_DYN shared library that cannot be run directly. */
int lib_add(int a, int b) {
    return a + b;
}

int lib_square(int x) {
    return x * x;
}
