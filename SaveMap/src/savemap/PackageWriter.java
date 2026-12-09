package savemap;

/**
 * Builds a .unr from MapPackage.
 * Header fields are written from the model. Table rows, export bodies, and
 * unrXX gaps are written from the bytes captured with those fields.
 * A round trip with no edits matches the source file.
 */
public final class PackageWriter {
    private PackageWriter() {
    }

    public static byte[] write(MapPackage map) {
        byte[] out = new byte[map.fileSize];
        writeHeader(out, map.header);
        for (MapName row : map.names) {
            Bytes.copy(out, row.offset, row.raw);
        }
        for (MapImport row : map.imports) {
            Bytes.copy(out, row.offset, row.raw);
        }
        for (MapExport row : map.exports) {
            Bytes.copy(out, row.tableOffset, row.raw);
            if (row.serialSize > 0) {
                Bytes.copy(out, row.serialOffset, row.body);
            }
        }
        for (MapGap gap : map.gaps) {
            Bytes.copy(out, gap.offset, gap.raw);
        }
        return out;
    }

    private static void writeHeader(byte[] out, MapHeader header) {
        Bytes.putI32(out, 0x00, header.magic);
        Bytes.putU16(out, 0x04, header.version);
        Bytes.putU16(out, 0x06, header.licensee);
        Bytes.putI32(out, 0x08, header.packageFlags);
        Bytes.putI32(out, 0x0c, header.nameCount);
        Bytes.putI32(out, 0x10, header.nameOffset);
        Bytes.putI32(out, 0x14, header.exportCount);
        Bytes.putI32(out, 0x18, header.exportOffset);
        Bytes.putI32(out, 0x1c, header.importCount);
        Bytes.putI32(out, 0x20, header.importOffset);
        Bytes.copy(out, 0x24, header.guid);
        Bytes.putI32(out, 0x34, header.generations.size());
        int at = 0x38;
        for (MapGeneration generation : header.generations) {
            Bytes.putI32(out, at, generation.exportCount);
            Bytes.putI32(out, at + 4, generation.nameCount);
            at += 8;
        }
        if (at != header.headerEnd) {
            throw new IllegalStateException("headerEnd " + header.headerEnd + " but wrote " + at);
        }
    }
}
