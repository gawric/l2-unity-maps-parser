package savemap.unr;

import savemap.MapExport;
import savemap.MapPackage;

/**
 * Exact High Elf disk layout recovered from UStaticMeshInstance::Serialize.
 * No mask/count heuristic is used. The old pre-112 compatibility branch is outside this reader.
 */
public final class UnrStaticMeshInstanceReader {
    private UnrStaticMeshInstanceReader() {
    }

    public static UnrStaticMeshInstance read(MapPackage map, MapExport export, UnrObjectProperties properties) {
        UnrStaticMeshInstance result = new UnrStaticMeshInstance();
        result.bodySize = export.body.length;
        result.tailAt = properties.tailAt;
        result.parsedEnd = properties.tailAt;
        UnrNative.Cursor in = new UnrNative.Cursor(export.body, properties.tailAt, export.body.length);
        try {
            if (!properties.complete) {
                throw new IllegalArgumentException("property block is incomplete: " + properties.error);
            }
            int version = map.header.version;
            int licensee = map.header.licensee;
            if (version < 112) {
                throw new IllegalArgumentException("version " + version + " uses the unimplemented pre-112 color compatibility branch");
            }

            int start = in.pos;
            result.colors.start = start;
            result.colors.countAt = in.pos;
            result.colors.count = in.compact();
            in.requireCount(result.colors.count, 4, 4, "FRawColorStream.Colors");
            result.colors.dataAt = in.pos;
            for (int i = 0; i < result.colors.count; i++) {
                UnrStaticMeshInstance.Color color = new UnrStaticMeshInstance.Color();
                color.index = i;
                color.offset = in.pos;
                color.b = in.u8();
                color.g = in.u8();
                color.r = in.u8();
                color.a = in.u8();
                result.colors.values.add(color);
            }
            result.colors.dataEnd = in.pos;
            result.colors.revisionAt = in.pos;
            result.colors.revision = in.i32();
            result.colors.end = in.pos;
            result.ranges.add(new UnrNative.Range("FRawColorStream", start, in.pos));

            if (version >= 110) {
                readLightArray(in, result.lightRecordsA, "LightRecordsA", result.ranges);
            }
            if (licensee >= 4) {
                readLightArray(in, result.lightRecordsB, "LightRecordsB_SunSlots", result.ranges);
            }
            if (licensee >= 12) {
                result.field68At = in.pos;
                result.field68 = in.compact();
                result.ranges.add(new UnrNative.Range("Field68", result.field68At, in.pos));
                result.field6CAt = in.pos;
                result.field6C = in.compact();
                result.ranges.add(new UnrNative.Range("Field6C", result.field6CAt, in.pos));
            }
            if (version >= 124) {
                start = in.pos;
                result.intArrayEC.start = start;
                result.intArrayEC.countAt = in.pos;
                result.intArrayEC.count = in.compact();
                in.requireCount(result.intArrayEC.count, 4, version >= 125 ? 8 : 0, "IntArrayEC");
                result.intArrayEC.valuesAt = in.pos;
                for (int i = 0; i < result.intArrayEC.count; i++) {
                    result.intArrayEC.valueOffsets.add(in.pos);
                    result.intArrayEC.values.add(in.i32());
                }
                result.intArrayEC.end = in.pos;
                result.ranges.add(new UnrNative.Range("IntArrayEC", start, in.pos));
            }
            if (version >= 125) {
                result.fieldF8At = in.pos;
                result.fieldF8 = in.i32();
                result.ranges.add(new UnrNative.Range("FieldF8", result.fieldF8At, in.pos));
                result.fieldFCAt = in.pos;
                result.fieldFC = in.i32();
                result.ranges.add(new UnrNative.Range("FieldFC", result.fieldFCAt, in.pos));
            }
            result.parsedEnd = in.pos;
            if (in.remaining() != 0) {
                throw new IllegalArgumentException("unparsed trailing bytes at " + in.pos
                        + ", count=" + in.remaining());
            }
            result.complete = true;
        } catch (RuntimeException e) {
            result.complete = false;
            result.errorAt = in.pos;
            result.parsedEnd = in.pos;
            result.error = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        return result;
    }

    private static void readLightArray(UnrNative.Cursor in, UnrStaticMeshInstance.LightArray array,
            String field, java.util.List<UnrNative.Range> ranges) {
        int start = in.pos;
        array.start = start;
        array.countAt = in.pos;
        array.count = in.compact();
        // Minimum record: one-byte ref, one-byte zero mask count, four-byte tail.
        in.requireCount(array.count, 6, 0, field);
        array.recordsAt = in.pos;
        for (int i = 0; i < array.count; i++) {
            UnrStaticMeshInstance.LightRecord record = new UnrStaticMeshInstance.LightRecord();
            record.index = i;
            record.start = in.pos;
            record.objectRefAt = in.pos;
            record.objectRef = in.compact();
            record.maskCountAt = in.pos;
            record.maskCount = in.compact();
            in.requireCount(record.maskCount, 1, 4, field + "[" + i + "].Mask");
            record.maskAt = in.pos;
            record.mask = in.take(record.maskCount);
            for (int byteIndex = 0; byteIndex < record.mask.length; byteIndex++) {
                int value = record.mask[byteIndex] & 0xFF;
                for (int bit = 0; bit < 8; bit++) {
                    if ((value & (1 << bit)) != 0) {
                        record.setBits.add(byteIndex * 8 + bit);
                    }
                }
            }
            record.tailValueAt = in.pos;
            record.tailValue = in.i32();
            record.end = in.pos;
            array.records.add(record);
        }
        array.end = in.pos;
        ranges.add(new UnrNative.Range(field, start, in.pos));
    }
}
