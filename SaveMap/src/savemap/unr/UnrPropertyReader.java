package savemap.unr;

import savemap.MapExport;
import savemap.MapPackage;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Shared High Elf tagged-property reader.
 *
 * The reader is deliberately separate from class-specific native tails. It never
 * discards bytes: every tag retains its raw representation and everything after
 * None remains the object's native tail until a class reader owns it.
 */
public final class UnrPropertyReader {
    private static final int HAS_STACK = 1 << 25;
    private static final Charset EUC_KR = Charset.forName("EUC-KR");

    private UnrPropertyReader() {
    }

    public static UnrObjectProperties read(MapPackage map, MapExport export) {
        UnrObjectProperties result = new UnrObjectProperties();
        Cursor in = new Cursor(export.body, 0, export.body.length);
        int noneName = nameIndex(map, "None");
        try {
            if ((export.objectFlags & HAS_STACK) != 0) {
                in.compact();
                in.compact();
                in.take(8);
                in.i32();
                in.compact();
            }
            result.propertiesAt = in.pos;
            result.stackBytes = in.pos;

            while (in.remaining() > 0) {
                int start = in.pos;
                int propertyName = in.compact();
                if (propertyName == noneName) {
                    result.noneAt = start;
                    result.noneEnd = in.pos;
                    result.propEnd = in.pos;
                    result.complete = true;
                    break;
                }

                UnrProperty property = new UnrProperty();
                property.ordinal = result.properties.size();
                property.start = start;
                property.nameIndex = propertyName;
                property.name = map.nameText(propertyName);
                property.infoAt = in.pos;
                property.info = in.u8();
                property.type = property.info & 0x0F;
                property.sizeType = (property.info >> 4) & 0x07;
                property.arrayFlag = (property.info & 0x80) != 0;

                if (property.type == 10) {
                    property.structNameIndex = in.compact();
                    property.structName = map.nameText(property.structNameIndex);
                }
                property.declaredSize = readSize(property.sizeType, in);
                if (property.declaredSize < 0) {
                    throw new IllegalArgumentException("negative property size " + property.declaredSize);
                }

                if (property.type == 3) {
                    property.boolValue = property.arrayFlag;
                    property.size = 0;
                } else {
                    property.size = property.declaredSize;
                    if (property.arrayFlag) {
                        property.arrayIndex = in.compact();
                    }
                }

                property.headerEnd = in.pos;
                property.dataAt = in.pos;
                long end = (long) property.dataAt + property.size;
                if (end > export.body.length) {
                    throw new IllegalArgumentException("payload " + property.dataAt + ".." + end
                            + " exceeds body " + export.body.length);
                }
                property.end = (int) end;
                decodeValue(map, export.body, property);
                in.pos = property.end;
                property.raw = Arrays.copyOfRange(export.body, property.start, property.end);
                result.properties.add(property);
            }

            if (!result.complete) {
                result.propEnd = export.body.length;
                if (result.error == null) {
                    result.error = noneName < 0 ? "name table has no None" : "property block has no None terminator";
                    result.errorAt = in.pos;
                }
            }
        } catch (RuntimeException e) {
            result.complete = false;
            result.errorAt = in.pos;
            result.error = e.getClass().getSimpleName() + ": " + e.getMessage();
            result.propEnd = Math.max(result.propertiesAt, Math.min(in.pos, export.body.length));
        }
        result.tailAt = result.propEnd;
        result.tailSize = export.body.length - result.propEnd;
        return result;
    }

    private static void decodeValue(MapPackage map, byte[] body, UnrProperty property) {
        if (property.type == 3) {
            property.value = Boolean.toString(property.boolValue);
            return;
        }
        Cursor value = new Cursor(body, property.dataAt, property.end);
        switch (property.type) {
            case 1 -> {
                if (property.size == 1) {
                    int number = value.u8();
                    property.value = Integer.toString(number);
                    property.numericValue = (double) number;
                }
            }
            case 2 -> {
                if (property.size == 4) {
                    int number = value.i32();
                    property.value = Integer.toString(number);
                    property.numericValue = (double) number;
                }
            }
            case 4 -> {
                if (property.size == 4) {
                    float number = Float.intBitsToFloat(value.i32());
                    property.value = Float.toString(number);
                    if (Float.isFinite(number)) {
                        property.numericValue = (double) number;
                    }
                }
            }
            case 5, 8 -> {
                if (property.size > 0) {
                    int ref = value.compact();
                    property.objectRef = ref;
                    property.value = referenceText(map, ref);
                    if (value.pos != property.end) {
                        property.warnings.add("object reference width " + (value.pos - property.dataAt)
                                + " != payload " + property.size);
                    }
                }
            }
            case 6 -> {
                if (property.size > 0) {
                    int name = value.compact();
                    property.nameValueIndex = name;
                    property.value = map.nameText(name);
                    if (value.pos != property.end) {
                        property.warnings.add("name width " + (value.pos - property.dataAt)
                                + " != payload " + property.size);
                    }
                }
            }
            case 7, 13 -> property.value = readText(value, property);
            case 9 -> decodeArray(map, body, property);
            case 11 -> {
                if (property.size == 12) {
                    property.value = floatText(value.i32()) + "," + floatText(value.i32()) + "," + floatText(value.i32());
                }
            }
            case 12 -> {
                if (property.size == 12) {
                    property.value = value.i32() + "," + value.i32() + "," + value.i32();
                }
            }
            default -> {
                // Struct/map/fixed-array payloads remain raw until their schema is known.
            }
        }
    }

    /**
     * Array tags do not carry their element type. Accept a schema only when its
     * elements consume the payload exactly. Ambiguous data stays without refs.
     */
    private static void decodeArray(MapPackage map, byte[] body, UnrProperty property) {
        property.arrayKind = "RAW";
        if (property.size == 0) {
            return;
        }
        try {
            Cursor prefix = new Cursor(body, property.dataAt, property.end);
            int candidateCount = prefix.compact();
            if (candidateCount < 0) {
                property.warnings.add("negative array count candidate; payload remains raw");
                return;
            }
            if (candidateCount == 0 && prefix.pos == property.end) {
                property.arrayKind = "EMPTY";
                property.arrayCount = 0;
                property.value = "[]";
                return;
            }

            ObjectArray objects = tryObjectArray(map, body, property);
            java.util.List<UnrObjectProperties> structs = tryStructArray(map, body, property);
            if (objects != null && structs == null) {
                property.arrayKind = "OBJECT_REFERENCES";
                property.arrayCount = objects.refs.size();
                property.arrayRefs.addAll(objects.refs);
                property.arrayRefOffsets.addAll(objects.offsets);
                java.util.List<String> values = new java.util.ArrayList<>();
                for (int ref : objects.refs) {
                    values.add(referenceText(map, ref));
                }
                property.value = "[" + String.join(", ", values) + "]";
            } else if (structs != null && objects == null) {
                property.arrayKind = "TAGGED_STRUCTS";
                property.arrayCount = structs.size();
                property.arrayElements.addAll(structs);
                property.value = "[" + structs.size() + " tagged structs]";
            } else if (objects != null) {
                property.arrayKind = "AMBIGUOUS";
                property.warnings.add("both object refs and tagged structs consume the payload exactly; count/refs not emitted");
            }
        } catch (RuntimeException e) {
            property.arrayKind = "RAW";
            property.arrayCount = -1;
            property.warnings.add("array prefix not decoded: " + e.getMessage());
        }
    }

    private static ObjectArray tryObjectArray(MapPackage map, byte[] body, UnrProperty property) {
        try {
            Cursor in = new Cursor(body, property.dataAt, property.end);
            int count = in.compact();
            if (count <= 0 || count > in.remaining()) {
                return null;
            }
            ObjectArray result = new ObjectArray();
            for (int i = 0; i < count; i++) {
                int offset = in.pos;
                int ref = in.compact();
                if (!validReference(map, ref)) {
                    return null;
                }
                result.refs.add(ref);
                result.offsets.add(offset);
            }
            return in.pos == property.end ? result : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static java.util.List<UnrObjectProperties> tryStructArray(
            MapPackage map, byte[] body, UnrProperty property) {
        try {
            Cursor in = new Cursor(body, property.dataAt, property.end);
            int count = in.compact();
            if (count <= 0 || count > in.remaining()) {
                return null;
            }
            java.util.List<UnrObjectProperties> result = new java.util.ArrayList<>();
            for (int i = 0; i < count; i++) {
                int elementStart = in.pos;
                MapExport slice = new MapExport();
                slice.body = Arrays.copyOfRange(body, elementStart, property.end);
                UnrObjectProperties element = read(map, slice);
                if (!element.complete || element.propEnd <= 0) {
                    return null;
                }
                int consumed = element.propEnd;
                translate(element, elementStart);
                result.add(element);
                in.pos = elementStart + consumed;
            }
            return in.pos == property.end ? result : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Translate a temporary slice's offsets back to the containing export body. */
    private static void translate(UnrObjectProperties block, int base) {
        block.propertiesAt += base;
        block.noneAt += base;
        block.noneEnd += base;
        block.propEnd += base;
        block.tailAt = block.propEnd;
        block.tailSize = 0;
        if (block.errorAt >= 0) {
            block.errorAt += base;
        }
        for (UnrProperty property : block.properties) {
            property.start += base;
            property.infoAt += base;
            property.headerEnd += base;
            property.dataAt += base;
            property.end += base;
            for (int i = 0; i < property.arrayRefOffsets.size(); i++) {
                property.arrayRefOffsets.set(i, property.arrayRefOffsets.get(i) + base);
            }
            for (UnrObjectProperties nested : property.arrayElements) {
                translate(nested, base);
            }
        }
    }

    private static final class ObjectArray {
        private final java.util.List<Integer> refs = new java.util.ArrayList<>();
        private final java.util.List<Integer> offsets = new java.util.ArrayList<>();
    }

    private static String readText(Cursor value, UnrProperty property) {
        if (property.size == 0) {
            return "";
        }
        try {
            int length = value.compact();
            if (length == 0) {
                return "";
            }
            boolean wide = length < 0;
            int bytes = wide ? Math.multiplyExact(-length, 2) : length;
            byte[] raw = value.take(bytes);
            int content = raw.length;
            int terminator = wide ? 2 : 1;
            if (content >= terminator) {
                boolean terminated = wide
                        ? raw[content - 1] == 0 && raw[content - 2] == 0
                        : raw[content - 1] == 0;
                if (terminated) {
                    content -= terminator;
                }
            }
            if (value.pos != property.end) {
                property.warnings.add("text decoding leaves " + (property.end - value.pos) + " payload bytes");
            }
            return new String(raw, 0, content, wide ? StandardCharsets.UTF_16LE : EUC_KR);
        } catch (RuntimeException e) {
            property.warnings.add("text not decoded: " + e.getMessage());
            return null;
        }
    }

    /** Read an ArrayProperty whose schema is known to be CompactIndex count + int32 elements. */
    public static int[] readInt32Array(UnrProperty property) {
        if (property == null || property.type != 9) {
            throw new IllegalArgumentException("int32 array requires an ArrayProperty");
        }
        Cursor in = new Cursor(property.raw, property.dataAt - property.start,
                property.end - property.start);
        int count = in.compact();
        if (count < 0) {
            throw new IllegalArgumentException("negative int32 array count " + count);
        }
        if (count > in.remaining() / 4) {
            throw new IllegalArgumentException("int32 array count " + count
                    + " exceeds payload " + in.remaining());
        }
        int[] result = new int[count];
        for (int i = 0; i < count; i++) {
            result[i] = in.i32();
        }
        if (in.pos != in.limit) {
            throw new IllegalArgumentException("int32 array leaves "
                    + (in.limit - in.pos) + " payload bytes");
        }
        return result;
    }

    private static String floatText(int bits) {
        return Float.toString(Float.intBitsToFloat(bits));
    }

    public static String referenceText(MapPackage map, int ref) {
        if (ref > 0 && ref <= map.exports.size()) {
            MapExport target = map.exports.get(ref - 1);
            return target.objectText == null ? map.nameText(target.objectName) : target.objectText;
        }
        if (ref < 0 && -ref <= map.imports.size()) {
            return map.imports.get(-ref - 1).objectText;
        }
        if (ref == 0) {
            return "null";
        }
        return "invalid:" + ref;
    }

    public static boolean validReference(MapPackage map, int ref) {
        return ref == 0 || ref > 0 && ref <= map.exports.size() || ref < 0 && -ref <= map.imports.size();
    }

    private static int nameIndex(MapPackage map, String text) {
        for (int i = 0; i < map.names.size(); i++) {
            if (text.equals(map.names.get(i).text)) {
                return i;
            }
        }
        return -1;
    }

    private static int readSize(int sizeType, Cursor in) {
        return switch (sizeType) {
            case 0 -> 1;
            case 1 -> 2;
            case 2 -> 4;
            case 3 -> 12;
            case 4 -> 16;
            case 5 -> in.u8();
            case 6 -> in.u16();
            case 7 -> in.i32();
            default -> throw new IllegalArgumentException("unknown size type " + sizeType);
        };
    }

    /** Bounds-checked little-endian and CompactIndex cursor. */
    private static final class Cursor {
        private final byte[] data;
        private final int limit;
        private int pos;

        private Cursor(byte[] data, int pos, int limit) {
            this.data = data;
            this.pos = pos;
            this.limit = limit;
        }

        private int remaining() {
            return limit - pos;
        }

        private int u8() {
            require(1);
            return data[pos++] & 0xFF;
        }

        private int u16() {
            return u8() | u8() << 8;
        }

        private int i32() {
            return u8() | u8() << 8 | u8() << 16 | u8() << 24;
        }

        private byte[] take(int count) {
            if (count < 0) {
                throw new IllegalArgumentException("negative byte count " + count);
            }
            require(count);
            byte[] out = Arrays.copyOfRange(data, pos, pos + count);
            pos += count;
            return out;
        }

        private int compact() {
            int output = 0;
            boolean negative = false;
            for (int i = 0; i < 5; i++) {
                int x = u8();
                if (i == 0) {
                    negative = (x & 0x80) != 0;
                    output = x & 0x3F;
                    if ((x & 0x40) == 0) {
                        return negative ? output == 0 ? Integer.MIN_VALUE : -output : output;
                    }
                } else if (i == 4) {
                    output |= (x & 0x1F) << 27;
                    return negative ? output == 0 ? Integer.MIN_VALUE : -output : output;
                } else {
                    output |= (x & 0x7F) << (6 + (i - 1) * 7);
                    if ((x & 0x80) == 0) {
                        return negative ? output == 0 ? Integer.MIN_VALUE : -output : output;
                    }
                }
            }
            throw new IllegalArgumentException("unterminated CompactIndex");
        }

        private void require(int count) {
            if (count < 0 || pos < 0 || count > limit - pos) {
                throw new IllegalArgumentException("read past limit at " + pos + ", count=" + count
                        + ", limit=" + limit);
            }
        }
    }
}
