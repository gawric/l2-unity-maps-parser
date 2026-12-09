package savemap;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Prints how one StaticMeshActor and the Level body are laid out.
 * Used to see where Location sits and where the actor list continues after None.
 */
public final class HouseInspect {
    private static final int HAS_STACK = 1 << 25;
    private static final Charset EUC_KR = Charset.forName("EUC-KR");

    private HouseInspect() {
    }

    public static void main(String[] args) throws Exception {
        Path in = Path.of(args.length > 0 ? args[0] : "17_25_Classic.unr");
        byte[] source = Files.readAllBytes(in);
        PackageCrypt crypt = PackageCrypt.open(source, in.getFileName().toString());
        MapPackage map = PackageReader.read(crypt.decode(source), in.getFileName().toString());
        StringBuilder out = new StringBuilder();
        checkExportEncoding(map, out);
        MapExport level = findClass(map, "Level");
        out.append("LEVEL index=").append(level.index)
                .append(" flags=").append(String.format("0x%08X", level.objectFlags))
                .append(" body=").append(level.body.length)
                .append(" outer=").append(level.outerRef).append('\n');
        ParsedObject parsed = parseObject(map, level);
        out.append("properties=").append(parsed.properties.size())
                .append(" propEnd=").append(parsed.propEnd)
                .append(" tail=").append(level.body.length - parsed.propEnd).append('\n');
        for (Prop prop : parsed.properties) {
            out.append("  ").append(prop).append('\n');
        }
        out.append("tailHead=").append(hex(level.body, parsed.propEnd, 96)).append('\n');
        describeTail(map, level.body, parsed.propEnd, out);

        int dumped = 0;
        for (MapExport actor : map.exports) {
            if (!"StaticMeshActor".equals(shortClass(actor)) || dumped >= 2) {
                continue;
            }
            dumped++;
            ParsedObject actorProps = parseObject(map, actor);
            out.append("RAWACTOR ").append(actor.index)
                    .append(" name=").append(map.nameText(actor.objectName))
                    .append(" flags=").append(String.format("0x%08X", actor.objectFlags))
                    .append(" outer=").append(actor.outerRef)
                    .append(" body=").append(actor.body.length)
                    .append(" propEnd=").append(actorProps.propEnd)
                    .append(" children=").append(children(map, actor.index + 1).size()).append('\n');
            for (Prop prop : actorProps.properties) {
                out.append("    ").append(prop);
                if (prop.type == 5 || prop.type == 8) {
                    out.append(" ").append(refText(map, prop.objectRef));
                }
                out.append('\n');
            }
            out.append("    head=").append(hex(actor.body, 0, 48)).append('\n');
        }
        int shown = 0;
        for (MapExport actor : map.exports) {
            if (!"StaticMeshActor".equals(shortClass(actor))) {
                continue;
            }
            List<MapExport> children = children(map, actor.index + 1);
            if (children.size() != 1 || !"StaticMeshInstance".equals(shortClass(children.get(0)))) {
                continue;
            }
            ParsedObject actorProps = parseObject(map, actor);
            Prop location = find(actorProps, "Location");
            Prop mesh = find(actorProps, "StaticMesh");
            if (location == null || mesh == null || location.size != 12) {
                continue;
            }
            if (shown >= 8) {
                break;
            }
            shown++;
            MapExport instance = children.get(0);
            out.append("ACTOR ").append(actor.index)
                    .append(" name=").append(map.nameText(actor.objectName))
                    .append(" flags=").append(String.format("0x%08X", actor.objectFlags))
                    .append(" body=").append(actor.body.length)
                    .append(" propEnd=").append(actorProps.propEnd)
                    .append(" tail=").append(actor.body.length - actorProps.propEnd)
                    .append(" loc=").append(vector(actor.body, location.dataAt))
                    .append(" mesh=").append(refText(map, mesh.objectRef))
                    .append(" instance=").append(instance.index)
                    .append(" instanceName=").append(map.nameText(instance.objectName))
                    .append(" instanceBody=").append(instance.body.length).append('\n');
            for (Prop prop : actorProps.properties) {
                if (prop.type == 5 || prop.name.equals("Location") || prop.name.equals("Rotation")
                        || prop.name.equals("DrawScale") || prop.name.equals("Tag")) {
                    out.append("    ").append(prop).append('\n');
                }
            }
            int hits = countCompact(actor.body, instance.index + 1);
            out.append("    instanceRefHits=").append(hits).append('\n');
        }
        MapExport probe = null;
        int mesh = 0;
        int inLevel = 0;
        for (MapExport actor : map.exports) {
            if (!"StaticMeshActor".equals(shortClass(actor))) {
                continue;
            }
            mesh++;
            int hits = countCompact(level.body, actor.index + 1);
            if (hits > 0) {
                inLevel++;
            }
            if (probe == null && actor.index + 1 >= 64) {
                probe = actor;
            }
        }
        out.append("meshActors=").append(mesh)
                .append(" referencedFromLevel=").append(inLevel).append('\n');
        if (probe != null) {
            out.append("probe ").append(probe.index)
                    .append(" hits=").append(countCompact(level.body, probe.index + 1)).append('\n');
        }
        walkArrays(map, level.body, 1, out);
        ParsedObject locActor = parseObject(map, map.exports.get(41));
        Prop location = find(locActor, "Location");
        if (location != null) {
            out.append("actor41loc=").append(vector(map.exports.get(41).body, location.dataAt)).append('\n');
        }
        // Instance outer of the first actor's StaticMeshInstance property.
        for (MapExport actor : map.exports) {
            if (!"StaticMeshActor".equals(shortClass(actor))) {
                continue;
            }
            ParsedObject actorProps = parseObject(map, actor);
            Prop inst = find(actorProps, "StaticMeshInstance");
            if (inst == null || inst.objectRef <= 0) {
                continue;
            }
            MapExport instance = map.exports.get(inst.objectRef - 1);
            out.append("instanceOuter actor=").append(actor.index)
                    .append(" instance=").append(instance.index)
                    .append(" outer=").append(instance.outerRef)
                    .append(" class=").append(shortClass(instance)).append('\n');
            break;
        }
        Path report = Path.of("out", "house-inspect.txt");
        Files.createDirectories(report.getParent());
        Files.writeString(report, out.toString());
        System.out.println("wrote " + report.toAbsolutePath() + " chars " + out.length());
    }

    private static void checkExportEncoding(MapPackage map, StringBuilder out) {
        int mismatch = 0;
        int first = -1;
        for (MapExport row : map.exports) {
            byte[] encoded = encodeExport(row);
            if (!java.util.Arrays.equals(encoded, row.raw)) {
                mismatch++;
                if (first < 0) {
                    first = row.index;
                }
            }
        }
        out.append("exportReencodeMismatch=").append(mismatch);
        if (first >= 0) {
            out.append(" first=").append(first);
        }
        out.append('\n');
    }

    static byte[] encodeExport(MapExport row) {
        java.io.ByteArrayOutputStream raw = new java.io.ByteArrayOutputStream();
        writeCompact(raw, row.classRef);
        writeCompact(raw, row.superRef);
        writeI32(raw, row.outerRef);
        writeCompact(raw, row.objectName);
        writeI32(raw, row.objectFlags);
        writeCompact(raw, row.serialSize);
        writeCompact(raw, row.serialOffset);
        return raw.toByteArray();
    }

    private static void describeTail(MapPackage map, byte[] body, int at, StringBuilder out) {
        int none = nameIndex(map, "None");
        out.append("noneName=").append(none).append('\n');
        // Hypothesis: int32 count, int32 max, then compact actor refs, then FURL.
        if (at + 8 <= body.length) {
            int count = i32(body, at);
            int max = i32(body, at + 4);
            out.append("i32pair count=").append(count).append(" max=").append(max).append('\n');
        }
        int saved = at;
        try {
            Bytes cursor = new Bytes(body);
            cursor.pos = at;
            int count = cursor.compact();
            out.append("compactCount=").append(count).append(" after=").append(cursor.pos).append('\n');
            if (count > 0 && count < 20000) {
                int valid = 0;
                int zero = 0;
                int bad = 0;
                int sample = 0;
                StringBuilder samples = new StringBuilder();
                for (int i = 0; i < count && cursor.pos < body.length; i++) {
                    int start = cursor.pos;
                    int ref = cursor.compact();
                    if (validRef(map, ref)) {
                        valid++;
                        if (ref == 0) {
                            zero++;
                        }
                    } else {
                        bad++;
                    }
                    if (sample < 6 && ref != 0) {
                        samples.append(ref).append('=').append(refText(map, ref)).append("; ");
                        sample++;
                    }
                    if (cursor.pos == start) {
                        break;
                    }
                }
                out.append("compactRefs valid=").append(valid)
                        .append(" zero=").append(zero)
                        .append(" bad=").append(bad)
                        .append(" pos=").append(cursor.pos)
                        .append(" left=").append(body.length - cursor.pos).append('\n');
                out.append("samples ").append(samples).append('\n');
                out.append("afterRefs=").append(hex(body, cursor.pos, 64)).append('\n');
            }
        } catch (RuntimeException e) {
            out.append("compact parse failed ").append(e.getMessage()).append('\n');
        }
        try {
            Bytes cursor = new Bytes(body);
            cursor.pos = saved;
            int count = cursor.i32();
            int max = cursor.i32();
            if (count >= 0 && count < 20000 && max >= count && max < 100000) {
                java.util.Map<String, Integer> hist = new java.util.LinkedHashMap<>();
                int valid = 0;
                int bad = 0;
                int meshActors = 0;
                for (int i = 0; i < count && cursor.pos < body.length; i++) {
                    int ref = cursor.compact();
                    if (validRef(map, ref)) {
                        valid++;
                        String kind = ref > 0 ? shortClass(map.exports.get(ref - 1)) : "import";
                        hist.merge(kind, 1, Integer::sum);
                        if ("StaticMeshActor".equals(kind)) {
                            meshActors++;
                        }
                    } else {
                        bad++;
                    }
                }
                out.append("i32count+compact valid=").append(valid)
                        .append(" bad=").append(bad)
                        .append(" meshActors=").append(meshActors)
                        .append(" pos=").append(cursor.pos)
                        .append(" left=").append(body.length - cursor.pos).append('\n');
                hist.entrySet().stream()
                        .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                        .forEach(entry -> out.append("  list ").append(entry.getValue())
                                .append('\t').append(entry.getKey()).append('\n'));
                parseAfterActors(map, body, cursor.pos, out);
            }
        } catch (RuntimeException e) {
            out.append("i32 parse failed ").append(e.getMessage()).append('\n');
        }
    }

    /** Level native tail is a run of TArray headers: int32 num, int32 max, then compact refs. */
    private static void walkArrays(MapPackage map, byte[] body, int at, StringBuilder out) {
        Bytes cursor = new Bytes(body);
        cursor.pos = at;
        int n = 0;
        while (cursor.pos + 8 <= body.length && n < 12) {
            int count = cursor.i32();
            int max = cursor.i32();
            if (count < 0 || count > 8000 || max != count) {
                out.append("array stop count=").append(count).append(" max=").append(max)
                        .append(" pos=").append(cursor.pos).append('\n');
                break;
            }
            java.util.Map<String, Integer> hist = new java.util.LinkedHashMap<>();
            int bad = 0;
            int mark = cursor.pos;
            for (int i = 0; i < count; i++) {
                if (cursor.pos >= body.length) {
                    bad++;
                    break;
                }
                int ref = cursor.compact();
                if (!validRef(map, ref) || ref <= 0) {
                    bad++;
                    continue;
                }
                hist.merge(shortClass(map.exports.get(ref - 1)), 1, Integer::sum);
            }
            out.append("array").append(n)
                    .append(" count=").append(count)
                    .append(" bad=").append(bad)
                    .append(" bytes=").append(cursor.pos - mark)
                    .append(" pos=").append(cursor.pos)
                    .append(" left=").append(body.length - cursor.pos).append('\n');
            hist.entrySet().stream()
                    .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                    .limit(8)
                    .forEach(entry -> out.append("  ").append(entry.getValue()).append('\t').append(entry.getKey()).append('\n'));
            if (bad > count / 10) {
                break;
            }
            n++;
        }
        out.append("arraysEnd=").append(cursor.pos).append(" left=").append(body.length - cursor.pos).append('\n');
        if (cursor.pos < body.length) {
            out.append("rest=").append(hex(body, cursor.pos, 64)).append('\n');
        }
    }

    /** FURL then whatever ULevel writes after the first object array. */
    private static void parseAfterActors(MapPackage map, byte[] body, int at, StringBuilder out) {
        Bytes cursor = new Bytes(body);
        cursor.pos = at;
        out.append("url.protocol=").append(readLine(cursor)).append('\n');
        out.append("url.host=").append(readLine(cursor)).append('\n');
        out.append("url.map=").append(readLine(cursor)).append('\n');
        out.append("url.portal=").append(readLine(cursor)).append('\n');
        int opCount = cursor.compact();
        out.append("url.opCount=").append(opCount).append('\n');
        if (opCount < 0 || opCount > 64) {
            out.append("url stop pos=").append(cursor.pos).append('\n');
            return;
        }
        for (int i = 0; i < opCount; i++) {
            out.append("url.op").append(i).append('=').append(readLine(cursor)).append('\n');
        }
        int port = cursor.i32();
        int valid = cursor.i32();
        out.append("url.port=").append(port).append(" valid=").append(valid)
                .append(" pos=").append(cursor.pos)
                .append(" left=").append(body.length - cursor.pos).append('\n');
        out.append("afterUrl=").append(hex(body, cursor.pos, 80)).append('\n');
        // ULevel: one compact ref, one float, one compact ref, 16 compact refs, then a counted blob.
        int model = cursor.compact();
        float time = Float.intBitsToFloat(cursor.i32());
        int other = cursor.compact();
        out.append("level.model=").append(model).append(' ').append(refText(map, model))
                .append(" time=").append(time)
                .append(" other=").append(other).append(' ').append(refText(map, other)).append('\n');
        StringBuilder zones = new StringBuilder();
        for (int i = 0; i < 16; i++) {
            int ref = cursor.compact();
            if (i > 0) {
                zones.append(' ');
            }
            zones.append(ref);
        }
        out.append("level.zones=").append(zones).append('\n');
        int pairs = cursor.compact();
        out.append("level.pairs=").append(pairs).append(" pos=").append(cursor.pos)
                .append(" left=").append(body.length - cursor.pos).append('\n');
    }

    private static String readLine(Bytes cursor) {
        int len = cursor.compact();
        if (len == 0) {
            return "";
        }
        if (len > 0) {
            byte[] raw = cursor.take(len);
            int end = raw.length;
            if (end > 0 && raw[end - 1] == 0) {
                end--;
            }
            return new String(raw, 0, end, EUC_KR);
        }
        byte[] raw = cursor.take(-len * 2);
        int chars = raw.length / 2;
        if (chars > 0) {
            chars--;
        }
        return new String(raw, 0, chars * 2, StandardCharsets.UTF_16LE);
    }

    private static boolean validRef(MapPackage map, int ref) {
        if (ref == 0) {
            return true;
        }
        if (ref > 0) {
            return ref <= map.exports.size();
        }
        return -ref <= map.imports.size();
    }

    public static ParsedObject parseObject(MapPackage map, MapExport export) {
        Bytes in = new Bytes(export.body);
        if ((export.objectFlags & HAS_STACK) != 0) {
            in.compact();
            in.compact();
            in.take(8);
            in.i32();
            in.compact();
        }
        ParsedObject parsed = new ParsedObject();
        int none = nameIndex(map, "None");
        while (in.pos < export.body.length) {
            int name = in.compact();
            if (name == none) {
                break;
            }
            Prop prop = new Prop();
            prop.name = map.nameText(name);
            int info = in.u8();
            prop.type = info & 0x0F;
            int sizeType = (info >> 4) & 0x07;
            boolean array = (info & 0x80) != 0;
            prop.array = array;
            if (prop.type == 10) {
                prop.structName = map.nameText(in.compact());
            }
            prop.size = readSize(sizeType, in);
            if (array && prop.type != 3) {
                prop.arrayIndex = in.compact();
            }
            prop.dataAt = in.pos;
            if (prop.type == 5 || prop.type == 8) {
                int mark = in.pos;
                prop.objectRef = in.compact();
                if (in.pos - mark != prop.size && prop.size > 0) {
                    in.pos = mark + prop.size;
                }
            } else if (prop.size > 0) {
                in.pos += prop.size;
            }
            parsed.properties.add(prop);
        }
        parsed.propEnd = in.pos;
        return parsed;
    }

    private static int readSize(int sizeType, Bytes in) {
        return switch (sizeType) {
            case 0 -> 1;
            case 1 -> 2;
            case 2 -> 4;
            case 3 -> 12;
            case 4 -> 16;
            case 5 -> in.u8();
            case 6 -> in.u16();
            case 7 -> in.i32();
            default -> 0;
        };
    }

    static int nameIndex(MapPackage map, String text) {
        for (MapName name : map.names) {
            if (text.equals(name.text)) {
                return name.index;
            }
        }
        return -1;
    }

    private static MapExport findClass(MapPackage map, String shortName) {
        for (MapExport export : map.exports) {
            if (shortName.equals(shortClass(export))) {
                return export;
            }
        }
        throw new IllegalStateException("no " + shortName);
    }

    public static String shortClass(MapExport export) {
        String name = export.classFullName == null ? "" : export.classFullName;
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(dot + 1) : name;
    }

    static List<MapExport> children(MapPackage map, int outerRef) {
        List<MapExport> list = new ArrayList<>();
        for (MapExport export : map.exports) {
            if (export.outerRef == outerRef) {
                list.add(export);
            }
        }
        return list;
    }

    private static Prop find(ParsedObject parsed, String name) {
        for (Prop prop : parsed.properties) {
            if (name.equals(prop.name)) {
                return prop;
            }
        }
        return null;
    }

    private static String vector(byte[] body, int at) {
        return String.format(Locale.US, "(%.1f, %.1f, %.1f)", f32(body, at), f32(body, at + 4), f32(body, at + 8));
    }

    private static float f32(byte[] body, int at) {
        return Float.intBitsToFloat(i32(body, at));
    }

    private static int i32(byte[] body, int at) {
        return (body[at] & 0xFF)
                | ((body[at + 1] & 0xFF) << 8)
                | ((body[at + 2] & 0xFF) << 16)
                | ((body[at + 3] & 0xFF) << 24);
    }

    public static String refText(MapPackage map, int ref) {
        if (ref > 0 && ref <= map.exports.size()) {
            MapExport export = map.exports.get(ref - 1);
            return shortClass(export) + ":" + map.nameText(export.objectName);
        }
        if (ref < 0 && -ref <= map.imports.size()) {
            return map.imports.get(-ref - 1).objectText;
        }
        return "ref" + ref;
    }

    private static int countCompact(byte[] body, int value) {
        byte[] encoded = compactBytes(value);
        int hits = 0;
        for (int i = 0; i + encoded.length <= body.length; i++) {
            boolean same = true;
            for (int j = 0; j < encoded.length; j++) {
                if (body[i + j] != encoded[j]) {
                    same = false;
                    break;
                }
            }
            if (same) {
                hits++;
            }
        }
        return hits;
    }

    static byte[] compactBytes(int value) {
        java.io.ByteArrayOutputStream raw = new java.io.ByteArrayOutputStream();
        writeCompact(raw, value);
        return raw.toByteArray();
    }

    static void writeCompact(java.io.ByteArrayOutputStream raw, int value) {
        boolean negative = value < 0;
        int magnitude = value;
        if (negative) {
            if (value == Integer.MIN_VALUE) {
                raw.write(0x80);
                return;
            }
            magnitude = -value;
        }
        int first = magnitude & 0x3F;
        if (negative) {
            first |= 0x80;
        }
        int rest = magnitude >>> 6;
        if (rest == 0) {
            raw.write(first);
            return;
        }
        raw.write(first | 0x40);
        while (rest != 0) {
            int piece = rest & 0x7F;
            rest >>>= 7;
            if (rest != 0) {
                piece |= 0x80;
            }
            raw.write(piece);
        }
    }

    static void writeI32(java.io.ByteArrayOutputStream raw, int value) {
        raw.write(value & 0xFF);
        raw.write((value >> 8) & 0xFF);
        raw.write((value >> 16) & 0xFF);
        raw.write((value >> 24) & 0xFF);
    }

    private static String hex(byte[] body, int at, int count) {
        StringBuilder text = new StringBuilder();
        int end = Math.min(body.length, at + count);
        for (int i = at; i < end; i++) {
            if (i > at) {
                text.append(' ');
            }
            text.append(String.format("%02X", body[i]));
        }
        return text.toString();
    }

    public static final class ParsedObject {
        public final List<Prop> properties = new ArrayList<>();
        public int propEnd;
    }

    public static final class Prop {
        public String name;
        public int type;
        public int size;
        public boolean array;
        public int arrayIndex;
        public String structName;
        public int dataAt;
        public int objectRef;

        @Override
        public String toString() {
            String extra = structName == null ? "" : " struct=" + structName;
            String idx = array ? " [" + arrayIndex + "]" : "";
            String ref = (type == 5 || type == 8) ? " -> " + objectRef : "";
            return name + idx + " type=" + type + " size=" + size + extra + ref;
        }
    }
}
