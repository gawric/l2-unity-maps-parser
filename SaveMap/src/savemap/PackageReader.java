package savemap;

import java.nio.charset.Charset;
import java.util.Arrays;

/**
 * Splits a package into MapPackage.
 * Covered ranges are the header, each table row, and each export body.
 * Everything left becomes unr01, unr02, ...
 */
public final class PackageReader {
    public static final int MAGIC = 0x9E2A83C1;
    private static final Charset NAMES = Charset.forName("EUC-KR");

    private PackageReader() {
    }

    public static MapPackage read(byte[] file, String sourceName) {
        if (file.length < 0x38) {
            throw new IllegalArgumentException("package is shorter than a header");
        }
        MapPackage map = new MapPackage();
        map.sourceName = sourceName;
        map.fileSize = file.length;
        Bytes in = new Bytes(file);

        map.header.magic = in.i32();
        if (map.header.magic != MAGIC) {
            throw new IllegalArgumentException("not a Lineage package, magic=" + Integer.toHexString(map.header.magic));
        }
        map.header.version = in.u16();
        map.header.licensee = in.u16();
        map.header.packageFlags = in.i32();
        map.header.nameCount = in.i32();
        map.header.nameOffset = in.i32();
        map.header.exportCount = in.i32();
        map.header.exportOffset = in.i32();
        map.header.importCount = in.i32();
        map.header.importOffset = in.i32();
        map.header.guid = in.take(16);
        int generationCount = in.i32();
        for (int i = 0; i < generationCount; i++) {
            map.header.generations.add(new MapGeneration(in.i32(), in.i32()));
        }
        map.header.headerEnd = in.pos;

        readNames(file, map);
        readImports(file, map);
        readExports(file, map);
        resolveNames(map);
        collectGaps(file, map);
        return map;
    }

    private static void readNames(byte[] file, MapPackage map) {
        Bytes in = new Bytes(file);
        in.pos = map.header.nameOffset;
        for (int i = 0; i < map.header.nameCount; i++) {
            int start = in.pos;
            MapName row = new MapName();
            row.index = i;
            row.offset = start;
            row.text = in.text(NAMES);
            row.flags = in.i32();
            row.raw = Arrays.copyOfRange(file, start, in.pos);
            map.names.add(row);
        }
    }

    private static void readImports(byte[] file, MapPackage map) {
        Bytes in = new Bytes(file);
        in.pos = map.header.importOffset;
        for (int i = 0; i < map.header.importCount; i++) {
            int start = in.pos;
            MapImport row = new MapImport();
            row.index = i;
            row.offset = start;
            row.classPackage = in.compact();
            row.className = in.compact();
            row.outerRef = in.i32();
            row.objectName = in.compact();
            row.raw = Arrays.copyOfRange(file, start, in.pos);
            map.imports.add(row);
        }
    }

    private static void readExports(byte[] file, MapPackage map) {
        Bytes in = new Bytes(file);
        in.pos = map.header.exportOffset;
        for (int i = 0; i < map.header.exportCount; i++) {
            int start = in.pos;
            MapExport row = new MapExport();
            row.index = i;
            row.tableOffset = start;
            row.classRef = in.compact();
            row.superRef = in.compact();
            row.outerRef = in.i32();
            row.objectName = in.compact();
            row.objectFlags = in.i32();
            row.serialSize = in.compact();
            row.serialOffset = in.compact();
            row.raw = Arrays.copyOfRange(file, start, in.pos);
            if (row.serialSize > 0) {
                if (row.serialOffset < 0 || row.serialOffset + row.serialSize > file.length) {
                    throw new IllegalArgumentException("export " + i + " body is outside the file");
                }
                row.body = Arrays.copyOfRange(file, row.serialOffset, row.serialOffset + row.serialSize);
            } else {
                row.body = new byte[0];
            }
            map.exports.add(row);
        }
    }

    private static void resolveNames(MapPackage map) {
        for (MapImport row : map.imports) {
            row.classFullName = map.nameText(row.classPackage) + "." + map.nameText(row.className);
            row.objectText = fullName(map, -row.index - 1);
        }
        for (MapExport row : map.exports) {
            row.classFullName = fullName(map, row.classRef);
            row.objectText = fullName(map, row.index + 1);
        }
    }

    /** Object reference: positive export, negative import, 0 empty. Walks outers. */
    private static String fullName(MapPackage map, int ref) {
        if (ref > 0) {
            MapExport export = map.exports.get(ref - 1);
            String leaf = map.nameText(export.objectName);
            String outer = fullName(map, export.outerRef);
            return outer.isEmpty() ? leaf : outer + "." + leaf;
        }
        if (ref < 0) {
            MapImport imp = map.imports.get(-ref - 1);
            String leaf = map.nameText(imp.objectName);
            String outer = fullName(map, imp.outerRef);
            return outer.isEmpty() ? leaf : outer + "." + leaf;
        }
        return "";
    }

    private static void collectGaps(byte[] file, MapPackage map) {
        int[] owner = new int[file.length];
        Arrays.fill(owner, -1);
        cover(owner, 0, map.header.headerEnd, "header");
        for (MapName row : map.names) {
            cover(owner, row.offset, row.offset + row.raw.length, "name " + row.index);
        }
        for (MapImport row : map.imports) {
            cover(owner, row.offset, row.offset + row.raw.length, "import " + row.index);
        }
        for (MapExport row : map.exports) {
            cover(owner, row.tableOffset, row.tableOffset + row.raw.length, "export row " + row.index);
            if (row.serialSize > 0) {
                cover(owner, row.serialOffset, row.serialOffset + row.serialSize, "export body " + row.index);
            }
        }
        int gapIndex = 1;
        int i = 0;
        while (i < owner.length) {
            if (owner[i] != -1) {
                i++;
                continue;
            }
            int start = i;
            while (i < owner.length && owner[i] == -1) {
                i++;
            }
            String name = String.format("unr%02d", gapIndex++);
            map.gaps.add(new MapGap(name, start, Arrays.copyOfRange(file, start, i)));
        }
    }

    private static void cover(int[] owner, int from, int to, String who) {
        if (from < 0 || to > owner.length || from > to) {
            throw new IllegalArgumentException(who + " range " + from + ".." + to + " outside 0.." + owner.length);
        }
        for (int i = from; i < to; i++) {
            if (owner[i] != -1) {
                throw new IllegalArgumentException(who + " overlaps another range at " + i);
            }
            owner[i] = 1;
        }
    }

}
