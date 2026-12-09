package savemap.unr;

import java.util.ArrayList;
import java.util.List;

/** One serialized Unreal property tag, with header and payload offsets relative to the export body. */
public final class UnrProperty {
    public int ordinal;
    public int start;
    public int infoAt;
    public int headerEnd;
    public int dataAt;
    public int end;

    public int nameIndex;
    public String name;
    public int info;
    public int type;
    public int sizeType;
    /** Size encoded by the tag. Bool has no payload even when its size code maps to one. */
    public int declaredSize;
    /** Actual payload size in the file. Always zero for BoolProperty. */
    public int size;
    /** Raw 0x80 bit. For BoolProperty this is the value, not an array marker. */
    public boolean arrayFlag;
    /** Non-bool array index, or -1 when the tag has no array index. */
    public int arrayIndex = -1;
    public Boolean boolValue;

    public int structNameIndex = -1;
    public String structName;
    public Integer objectRef;
    public Integer nameValueIndex;
    public String value;
    public Double numericValue;

    /** Array count decoded from the payload prefix, or -1 when unavailable. */
    public int arrayCount = -1;
    /** EMPTY, OBJECT_REFERENCES, TAGGED_STRUCTS, AMBIGUOUS or RAW. */
    public String arrayKind;
    public final List<Integer> arrayRefs = new ArrayList<>();
    public final List<Integer> arrayRefOffsets = new ArrayList<>();
    /** Tagged struct elements with offsets translated to the containing export body. */
    public final List<UnrObjectProperties> arrayElements = new ArrayList<>();

    public final List<String> warnings = new ArrayList<>();
    /** Exact tag and payload bytes, retained independently of their interpretation. */
    public byte[] raw = new byte[0];

    public String typeName() {
        return typeName(type);
    }

    public static String typeName(int type) {
        return switch (type) {
            case 0 -> "None";
            case 1 -> "ByteProperty";
            case 2 -> "IntProperty";
            case 3 -> "BoolProperty";
            case 4 -> "FloatProperty";
            case 5 -> "ObjectProperty";
            case 6 -> "NameProperty";
            case 7 -> "StringProperty";
            case 8 -> "ClassProperty";
            case 9 -> "ArrayProperty";
            case 10 -> "StructProperty";
            case 11 -> "VectorProperty";
            case 12 -> "RotatorProperty";
            case 13 -> "StrProperty";
            case 14 -> "MapProperty";
            case 15 -> "FixedArrayProperty";
            default -> "UnknownProperty" + type;
        };
    }
}
