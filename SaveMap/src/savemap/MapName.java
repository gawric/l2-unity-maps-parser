package savemap;

/**
 * One row of the name table.
 * text is the readable name. raw is the exact file slice (compact length, bytes, flags)
 * and is what the writer puts back, so a charset round-trip cannot change the package.
 */
public final class MapName {
    public int index;
    public int offset;
    /** Name without the trailing 0. */
    public String text;
    /** Name flags. Stock packages usually store 0x00070010. */
    public int flags;
    public byte[] raw;
}
