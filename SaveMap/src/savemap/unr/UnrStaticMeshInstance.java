package savemap.unr;

import java.util.ArrayList;
import java.util.List;

/** Parsed High Elf UStaticMeshInstance native tail; offsets are relative to the export body. */
public final class UnrStaticMeshInstance {
    public static final String ASM_EVIDENCE = "UStaticMeshInstance::Serialize sub_209D7680 (0x209D7680)";

    public int bodySize;
    public int tailAt;
    public int parsedEnd;
    public boolean complete;
    public int errorAt = -1;
    public String error;
    public final List<UnrNative.Range> ranges = new ArrayList<>();

    public final ColorStream colors = new ColorStream();
    public final LightArray lightRecordsA = new LightArray();
    public final LightArray lightRecordsB = new LightArray();

    public int field68At = -1;
    public Integer field68;
    public int field6CAt = -1;
    public Integer field6C;
    public final IntArray intArrayEC = new IntArray();
    public int fieldF8At = -1;
    public Integer fieldF8;
    public int fieldFCAt = -1;
    public Integer fieldFC;

    public List<UnrNative.Range> unknownRanges() {
        return UnrNative.unknownRanges(ranges, tailAt, bodySize);
    }

    public static final class ColorStream {
        public int start = -1;
        public int end = -1;
        public int countAt = -1;
        public int count;
        public int dataAt = -1;
        public int dataEnd = -1;
        public int revisionAt = -1;
        public Integer revision;
        public final List<Color> values = new ArrayList<>();
    }

    public static final class Color {
        public int index;
        public int offset;
        public int b;
        public int g;
        public int r;
        public int a;
    }

    public static final class LightArray {
        public int start = -1;
        public int end = -1;
        public int countAt = -1;
        public int count;
        public int recordsAt = -1;
        public final List<LightRecord> records = new ArrayList<>();
    }

    public static final class LightRecord {
        public int index;
        public int start;
        public int end;
        public int objectRefAt;
        public int objectRef;
        public int maskCountAt;
        public int maskCount;
        public int maskAt;
        public byte[] mask = new byte[0];
        public int tailValueAt;
        public int tailValue;
        public final List<Integer> setBits = new ArrayList<>();
    }

    public static final class IntArray {
        public int start = -1;
        public int end = -1;
        public int countAt = -1;
        public int count;
        public int valuesAt = -1;
        public final List<Integer> values = new ArrayList<>();
        public final List<Integer> valueOffsets = new ArrayList<>();
    }
}
