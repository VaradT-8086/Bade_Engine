package edu.mitwpu.bade.binary;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * Bounds-checked little-endian reads over a whole file. Every read checks
 * {@code offset >= 0 && offset + length <= size} (with overflow detection) first.
 */
final class ByteSource {
    private final ByteBuffer buf;
    private final long size;

    ByteSource(ByteBuffer buf, long size) {
        this.buf = buf.order(ByteOrder.LITTLE_ENDIAN);
        this.size = size;
    }

    long size() { return size; }

    boolean inBounds(long offset, long length) {
        if (offset < 0 || length < 0) {
            return false;
        }
        long end;
        try {
            end = Math.addExact(offset, length);
        } catch (ArithmeticException e) {
            return false;
        }
        return end <= size;
    }

    void require(long offset, long length, String field) throws InvalidBinaryException {
        if (!inBounds(offset, length)) {
            throw new InvalidBinaryException(
                    String.format("Truncated or corrupt ELF: %s at offset 0x%x", field, offset));
        }
    }

    int u8(long offset, String field) throws InvalidBinaryException {
        require(offset, 1, field);
        return buf.get((int) offset) & 0xFF;
    }

    int u16(long offset, String field) throws InvalidBinaryException {
        require(offset, 2, field);
        return buf.getShort((int) offset) & 0xFFFF;
    }

    long u32(long offset, String field) throws InvalidBinaryException {
        require(offset, 4, field);
        return buf.getInt((int) offset) & 0xFFFFFFFFL;
    }

    long u64(long offset, String field) throws InvalidBinaryException {
        require(offset, 8, field);
        return buf.getLong((int) offset);
    }

    /** Copies bytes; returns an empty array if the range is not inside the file. */
    byte[] copy(long offset, long length) {
        if (!inBounds(offset, length) || length > Integer.MAX_VALUE) {
            return new byte[0];
        }
        byte[] out = new byte[(int) length];
        buf.get((int) offset, out);
        return out;
    }

    /**
     * Reads a NUL-terminated string at {@code index} inside a string table that occupies
     * [tableOffset, tableOffset + tableSize). Empty if the index is outside the table, or no
     * NUL is found within the table or within {@code maxLength} bytes.
     */
    Optional<String> cString(long tableOffset, long tableSize, long index, int maxLength) {
        if (index < 0 || tableSize <= 0 || index >= tableSize || !inBounds(tableOffset, tableSize)) {
            return Optional.empty();
        }
        long start = tableOffset + index;
        long limit = Math.min(tableSize - index, maxLength);
        for (long i = 0; i < limit; i++) {
            if (buf.get((int) (start + i)) == 0) {
                byte[] b = new byte[(int) i];
                buf.get((int) start, b);
                return Optional.of(new String(b, StandardCharsets.UTF_8));
            }
        }
        return Optional.empty();
    }
}
