package edu.mitwpu.bade.binary;

/**
 * Converts between runtime addresses (from the debugger) and static file addresses.
 * For non-PIE binaries the load base is 0, so both are equal.
 */
public final class AddressTranslator {
    private volatile long loadBase;

    public void setLoadBase(long base) { this.loadBase = base; }
    public long loadBase() { return loadBase; }
    public long toStatic(long runtime) { return runtime - loadBase; }
    public long toRuntime(long staticAddr) { return staticAddr + loadBase; }
}
