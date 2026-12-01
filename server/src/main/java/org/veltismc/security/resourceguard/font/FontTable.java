package org.veltismc.security.resourceguard.font;

/** One bounded copy of an SFNT table, with its exact file offset. */
public record FontTable(String tag, long offset, int length, byte[] data) {

    public int u16(int position) {
        if (position < 0 || position + 2 > data.length) {
            throw new IndexOutOfBoundsException("table read outside " + tag.trim());
        }
        return ((data[position] & 0xFF) << 8) | (data[position + 1] & 0xFF);
    }

    public long u32(int position) {
        if (position < 0 || position + 4 > data.length) {
            throw new IndexOutOfBoundsException("table read outside " + tag.trim());
        }
        return ((data[position] & 0xFFL) << 24) | ((data[position + 1] & 0xFFL) << 16)
                | ((data[position + 2] & 0xFFL) << 8) | (data[position + 3] & 0xFFL);
    }
}
