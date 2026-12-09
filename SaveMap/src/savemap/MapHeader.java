package savemap;

import java.util.ArrayList;
import java.util.List;

/**
 * Fixed header of a Lineage 2 package, bytes 0 .. headerEnd.
 * Layout matches l2io UnrealPackage.readHeader for the versions we load (130, 133).
 * Bytes that sit outside this header and outside the tables are MapGap, named unr01, unr02, ...
 */
public final class MapHeader {
    /** File signature. Always 0x9E2A83C1. */
    public int magic;
    /** Package version. 17_25 Classic is 133, 16_25 Classic is 130. Serialize branches on this. */
    public int version;
    /** Licensee version. L2 writes its own licensee next to the engine version. */
    public int licensee;
    /** Package flags. */
    public int packageFlags;
    public int nameCount;
    /** Absolute offset of the name table. */
    public int nameOffset;
    public int exportCount;
    /** Absolute offset of the export table. */
    public int exportOffset;
    public int importCount;
    /** Absolute offset of the import table. */
    public int importOffset;
    /** 16 raw GUID bytes, in the order they are stored in the file. */
    public byte[] guid;
    /**
     * One entry per save generation. exportCount and nameCount are the table sizes
     * at that generation. l2io names the second int importCount; on disk it is NameCount.
     */
    public final List<MapGeneration> generations = new ArrayList<>();
    /** First byte after the generation list. Tables may start later; the hole is a MapGap. */
    public int headerEnd;
}
