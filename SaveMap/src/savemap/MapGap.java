package savemap;

/**
 * Bytes that are not the header, not a table row, and not an export body.
 * Name is unr01, unr02, ... in file order. Do not drop these: the client
 * still has them inside the package even when we have no field name for them.
 */
public final class MapGap {
    public String name;
    public int offset;
    public byte[] raw;

    public MapGap(String name, int offset, byte[] raw) {
        this.name = name;
        this.offset = offset;
        this.raw = raw;
    }
}
