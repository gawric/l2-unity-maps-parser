package l2unpacker;

import acmi.l2.clientmod.io.ByteUtil;
import acmi.l2.clientmod.io.RandomAccess;
import acmi.l2.clientmod.io.UnrealPackage;
import acmi.l2.clientmod.unreal.UnrealSerializerFactory;
import acmi.l2.clientmod.unreal.core.ArrayProperty;
import acmi.l2.clientmod.unreal.core.BoolProperty;
import acmi.l2.clientmod.unreal.core.ByteProperty;
import acmi.l2.clientmod.unreal.core.Enum;
import acmi.l2.clientmod.unreal.core.FloatProperty;
import acmi.l2.clientmod.unreal.core.IntProperty;
import acmi.l2.clientmod.unreal.core.NameProperty;
import acmi.l2.clientmod.unreal.core.Object;
import acmi.l2.clientmod.unreal.core.ObjectProperty;
import acmi.l2.clientmod.unreal.core.Property;
import acmi.l2.clientmod.unreal.core.StrProperty;
import acmi.l2.clientmod.unreal.core.StructProperty;
import acmi.l2.clientmod.unreal.properties.L2Property;
import acmi.l2.clientmod.unreal.properties.PropertiesUtil;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static acmi.l2.clientmod.io.UnrealPackage.ObjectFlag.HasStack;
import static acmi.l2.clientmod.io.UnrealPackage.ObjectFlag.getFlags;
import static acmi.l2.clientmod.unreal.properties.PropertiesUtil.removeDefaults;

/**
 * Writes Emitter defaultproperties in the same UC layout as L2pe / other chronicles.
 */
@SuppressWarnings("unchecked")
final class EffectDecompiler {
    private static final Set<String> INDEXED_ZERO = Set.of(
            "ColorScale", "SizeScale", "VelocityScale", "RevolutionScale",
            "SpinScales", "SizeScaleVector", "UVPanner", "DissolveScale",
            "SubdivisionScale", "TextSubdivisions", "AnimRate",
            "SpawnSound", "Emitters", "Sounds", "MeshSpins",
            "BeamEndPoints", "HFScaleFactors", "LFScaleFactors", "CustomMaterials",
            "CollisionPlanes", "ControlPoints", "Skins"
    );
    private static final Set<String> OBJECT_ARRAYS = Set.of(
            "Emitters", "SpawnSound", "Sounds", "MeshSpins", "CustomMaterials", "Skins",
            "CastingAction", "ShotAction", "ExplosionAction", "PreshotAction",
            "UnionTargetAction", "ChannelingAction"
    );
    private static final Set<String> FLOAT_ARRAYS = Set.of(
            "HFScaleFactors", "LFScaleFactors", "AnimRate", "SubdivisionScale"
    );
    private static final Set<String> INT_ARRAYS = Set.of(
            "TextSubdivisions"
    );
    private static final Set<String> CLASS_PROP_ANCHORS = Set.of(
            "Emitters", "SpawnSound", "SoundRadius", "SoundVolume", "SoundPitchMin",
            "SoundPitchMax", "bNoDelete", "DrawScale", "AutoDestroy", "LifeSpan",
            "bRotEmitter", "bSunAffect", "bDirectional", "bLightChanged", "RotPerSecond",
            "CastingAction", "ShotAction", "ExplosionAction", "PreshotAction",
            "UnionTargetAction", "ChannelingAction", "AttachOn", "SkillID", "Desc",
            "ShotCameraEffectInfoClass", "AutoReplay"
    );

    private EffectDecompiler() {
    }

    static boolean hasParticleTemplates(UnrealSerializerFactory factory) {
        if (factory == null) {
            return false;
        }
        try {
            factory.getOrCreateObject("Engine.SpriteEmitter", UnrealSerializerFactory.IS_STRUCT);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static void warmup(UnrealSerializerFactory factory) {
        if (factory == null) {
            return;
        }
        for (String name : List.of(
                "Core.Object",
                "Engine.Actor",
                "Engine.ParticleEmitter",
                "Engine.SpriteEmitter",
                "Engine.MeshEmitter",
                "Engine.VertMeshEmitter",
                "Engine.BeamEmitter",
                "Engine.SparkEmitter",
                "Engine.TrailEmitter",
                "Engine.RibbonEmitter",
                "Engine.Emitter"
        )) {
            try {
                factory.getOrCreateObject(name, UnrealSerializerFactory.IS_STRUCT);
            } catch (Exception ignored) {
                // bundled Engine.u / Core.u may not contain every name
            }
        }
    }

    static boolean isEmitterClass(UnrealPackage up, UnrealPackage.ExportEntry entry) {
        return inheritsFrom(up, entry, "Emitter");
    }

    static boolean isSkillEffectClass(UnrealPackage up, UnrealPackage.ExportEntry entry) {
        return inheritsFrom(up, entry, "L2SkillEffect");
    }

    private static boolean inheritsFrom(UnrealPackage up, UnrealPackage.ExportEntry entry, String baseClass) {
        if (!"Class".equalsIgnoreCase(shortName(safeClass(entry)))) {
            return false;
        }
        UnrealPackage.Entry<?> parent = entry.getObjectSuperClass();
        for (int depth = 0; parent != null && depth < 64; depth++) {
            if (shortName(parent.getObjectFullName()).equalsIgnoreCase(baseClass)) {
                return true;
            }
            if (parent instanceof UnrealPackage.ExportEntry export) {
                parent = export.getObjectSuperClass();
                continue;
            }
            String parentName = shortName(parent.getObjectFullName());
            UnrealPackage.ExportEntry resolved = up.getExportTable().stream()
                    .filter(e -> "Class".equalsIgnoreCase(shortName(safeClass(e))))
                    .filter(e -> e.getObjectName().getName().equalsIgnoreCase(parentName))
                    .findFirst()
                    .orElse(null);
            parent = resolved == null ? null : resolved.getObjectSuperClass();
        }
        return false;
    }

    static boolean isParticleObject(UnrealPackage.ExportEntry entry) {
        String cls = shortName(safeClass(entry)).toLowerCase(Locale.ROOT);
        return cls.contains("emitter") && !cls.equals("emitter") && !cls.equals("class");
    }

    /** Raw tagged properties for map actors (Location, Tag, Emitters, ...). */
    static Map<String, String> readTaggedProperties(UnrealPackage up, UnrealPackage.ExportEntry entry) {
        String typeHint = safeClass(entry);
        if (typeHint == null || typeHint.isBlank() || "Unknown".equals(typeHint)) {
            typeHint = "Engine.Emitter";
        }
        return readTagged(up, entry.getObjectRawDataExternally(), typeHint, entry, false);
    }

    static String writeClass(UnrealPackage up, UnrealPackage.ExportEntry classEntry, List<UnrealPackage.ExportEntry> children, UnrealSerializerFactory factory) {
        String className = classEntry.getObjectName().getName();
        String superName = shortName(safeSuper(classEntry));
        StringBuilder uc = new StringBuilder();
        uc.append("class ").append(className).append(" extends ").append(superName).append(";\r\n\r\n");
        uc.append("defaultproperties\r\n{\r\n");

        Map<String, String> extras = readClassProperties(up, classEntry);
        Map<String, UnrealPackage.ExportEntry> childrenByName = new LinkedHashMap<>();
        for (UnrealPackage.ExportEntry child : children) {
            if (isParticleObject(child)) {
                childrenByName.put(child.getObjectName().getName().toLowerCase(Locale.ROOT), child);
            }
        }

        List<String> writtenRefs = new ArrayList<>();
        for (Map.Entry<String, String> ref : extras.entrySet()) {
            String baseName = ref.getKey().replaceFirst("\\(\\d+\\)$", "");
            if (!OBJECT_ARRAYS.contains(baseName)) {
                continue;
            }
            String objectName = referenceObjectName(ref.getValue());
            UnrealPackage.ExportEntry child = childrenByName.remove(objectName.toLowerCase(Locale.ROOT));
            if (child != null) {
                uc.append(formatBeginObject(up, child, factory, 1));
                uc.append("     ").append(ref.getKey()).append("=").append(ref.getValue()).append("\r\n");
                writtenRefs.add(ref.getKey());
            }
        }

        if (!childrenByName.isEmpty()) {
            if (isSkillEffectClass(up, classEntry)) {
                for (UnrealPackage.ExportEntry child : childrenByName.values()) {
                    uc.append(formatBeginObject(up, child, factory, 1));
                }
            } else {
                int slot = nextEmitterSlot(extras);
                for (UnrealPackage.ExportEntry child : childrenByName.values()) {
                    uc.append(formatBeginObject(up, child, factory, 1));
                    uc.append("     Emitters(").append(slot++).append(")=")
                            .append(shortName(safeClass(child))).append("'")
                            .append(child.getObjectName().getName()).append("'\r\n");
                }
            }
        }

        for (Map.Entry<String, String> extra : extras.entrySet()) {
            if (writtenRefs.contains(extra.getKey())) {
                continue;
            }
            uc.append("     ").append(extra.getKey()).append("=").append(extra.getValue()).append("\r\n");
        }
        uc.append("}\r\n");
        return uc.toString();
    }

    private static int nextEmitterSlot(Map<String, String> properties) {
        int max = -1;
        for (String key : properties.keySet()) {
            if (!key.startsWith("Emitters(") || !key.endsWith(")")) {
                continue;
            }
            try {
                max = Math.max(max, Integer.parseInt(key.substring(9, key.length() - 1)));
            } catch (NumberFormatException ignored) {
                // use next known slot
            }
        }
        return max + 1;
    }

    private static String formatBeginObject(UnrealPackage up, UnrealPackage.ExportEntry entry, UnrealSerializerFactory factory, int indent) {
        String pad = "     ".repeat(indent);
        String inner = "     ".repeat(indent + 1);
        StringBuilder sb = new StringBuilder();
        sb.append(pad).append("Begin Object Class=").append(shortName(safeClass(entry)))
                .append(" Name=").append(entry.getObjectName().getName()).append("\r\n");
        Map<String, String> props = readTagged(up, entry.getObjectRawDataExternally(), safeClass(entry), entry);
        for (Map.Entry<String, String> prop : props.entrySet()) {
            sb.append(inner).append(prop.getKey()).append("=").append(prop.getValue()).append("\r\n");
        }
        sb.append(pad).append("End Object\r\n");
        return sb.toString();
    }

    private static Map<String, String> readClassProperties(UnrealPackage up, UnrealPackage.ExportEntry classEntry) {
        byte[] raw = classEntry.getObjectRawDataExternally();
        Map<String, String> fromClass = readBestTagged(up, raw, "Engine.Emitter");
        if (fromClass.size() >= 2) {
            return fromClass;
        }
        String defaultName = "Default__" + classEntry.getObjectName().getName();
        for (UnrealPackage.ExportEntry entry : up.getExportTable()) {
            if (entry.getObjectName().getName().equalsIgnoreCase(defaultName)
                    || entry.getObjectInnerFullName().equalsIgnoreCase(defaultName)) {
                Map<String, String> fromDefault = readTagged(up, entry.getObjectRawDataExternally(), "Engine.Emitter", entry);
                if (fromDefault.size() > fromClass.size()) {
                    return fromDefault;
                }
            }
        }
        return fromClass;
    }

    private static Map<String, String> readBestTagged(UnrealPackage up, byte[] raw, String typeHint) {
        int offset = findTaggedOffset(up, raw);
        if (offset < 0) {
            return Map.of();
        }
        byte[] slice = new byte[raw.length - offset];
        System.arraycopy(raw, offset, slice, 0, slice.length);
        return readTagged(up, slice, typeHint, null);
    }

    private static int findTaggedOffset(UnrealPackage up, byte[] raw) {
        if (raw == null || raw.length < 2) {
            return -1;
        }
        int best = -1;
        int bestScore = 0;
        for (String anchor : CLASS_PROP_ANCHORS) {
            int nameIdx;
            try {
                nameIdx = up.nameReference(anchor);
            } catch (Exception e) {
                continue;
            }
            if (nameIdx < 0) {
                continue;
            }
            byte[] needle = ByteUtil.compactIntToByteArray(nameIdx);
            int found = 0;
            for (int i = 0; i + needle.length <= raw.length && found < 8; i++) {
                if (!startsWith(raw, i, needle) || !looksLikeProperty(up, raw, i)) {
                    continue;
                }
                found++;
                byte[] slice = new byte[raw.length - i];
                System.arraycopy(raw, i, slice, 0, slice.length);
                Map<String, String> parsed = readTagged(up, slice, "Engine.Emitter", null, false);
                int score = 0;
                for (String key : parsed.keySet()) {
                    String base = key.replaceAll("\\(.*\\)", "");
                    if (CLASS_PROP_ANCHORS.contains(base)) {
                        score++;
                    }
                }
                if (score > bestScore) {
                    bestScore = score;
                    best = i;
                }
            }
        }
        return bestScore >= 2 ? best : -1;
    }

    private static RandomAccess openAt(UnrealPackage up, byte[] raw, int offset, String hint) {
        ByteBuffer buf = ByteBuffer.wrap(raw, offset, raw.length - offset).slice();
        return RandomAccess.randomAccess(buf, hint, up.getFile().getCharset(), 0);
    }

    private static boolean looksLikeProperty(UnrealPackage up, byte[] raw, int offset) {
        try {
            RandomAccess ra = openAt(up, raw, offset, "probe");
            int nameIdx = ra.readCompactInt();
            String name = up.nameReference(nameIdx);
            if (name == null || name.equals("None") || name.length() > 64) {
                return false;
            }
            int info = ra.readUnsignedByte();
            int typeOrd = info & 0b1111;
            if (typeOrd <= 0 || typeOrd >= PropertiesUtil.Type.values().length) {
                return false;
            }
            PropertiesUtil.Type expected = expectedAnchorType(name);
            return expected == null || expected.ordinal() == typeOrd;
        } catch (Exception e) {
            return false;
        }
    }

    private static PropertiesUtil.Type expectedAnchorType(String name) {
        return switch (name) {
            case "Emitters", "SpawnSound", "CastingAction", "ShotAction", "ExplosionAction",
                    "PreshotAction", "UnionTargetAction", "ChannelingAction" -> PropertiesUtil.Type.ARRAY;
            case "SoundRadius", "SoundVolume", "SoundPitchMin", "SoundPitchMax",
                    "DrawScale", "LifeSpan" -> PropertiesUtil.Type.FLOAT;
            case "bNoDelete", "AutoDestroy", "bRotEmitter", "bSunAffect", "bDirectional",
                    "bLightChanged", "AutoReplay" -> PropertiesUtil.Type.BOOL;
            case "RotPerSecond" -> PropertiesUtil.Type.STRUCT;
            case "SkillID" -> PropertiesUtil.Type.INT;
            case "Desc" -> PropertiesUtil.Type.STR;
            case "AttachOn" -> PropertiesUtil.Type.BYTE;
            case "ShotCameraEffectInfoClass" -> PropertiesUtil.Type.OBJECT;
            default -> null;
        };
    }

    private static boolean startsWith(byte[] raw, int offset, byte[] needle) {
        if (offset + needle.length > raw.length) {
            return false;
        }
        for (int i = 0; i < needle.length; i++) {
            if (raw[offset + i] != needle[i]) {
                return false;
            }
        }
        return true;
    }

    private static Map<String, String> readTagged(UnrealPackage up, byte[] raw, String typeHint, UnrealPackage.ExportEntry entry) {
        return readTagged(up, raw, typeHint, entry, true);
    }

    private static Map<String, String> readTagged(
            UnrealPackage up,
            byte[] raw,
            String typeHint,
            UnrealPackage.ExportEntry entry,
            boolean reportWarnings
    ) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null || raw.length < 2) {
            return out;
        }
        try {
            RandomAccess ra = openAt(up, raw, 0, typeHint);
            if (entry != null) {
                skipHasStack(ra, entry);
            }
            while (ra.getPosition() < raw.length) {
                int nameIdx = ra.readCompactInt();
                String name;
                try {
                    name = up.nameReference(nameIdx);
                } catch (Exception e) {
                    break;
                }
                if (name == null || name.equals("None")) {
                    break;
                }
                int info = ra.readUnsignedByte();
                int typeOrd = info & 0b1111;
                int sizeType = (info >> 4) & 0b111;
                boolean arrayFlag = (info >> 7) != 0;
                String structName = null;
                if (typeOrd == PropertiesUtil.Type.STRUCT.ordinal()) {
                    structName = up.nameReference(ra.readCompactInt());
                }
                int size = readSize(sizeType, ra);
                int arrayIndex = 0;
                if (arrayFlag && typeOrd != PropertiesUtil.Type.BOOL.ordinal()) {
                    arrayIndex = ra.readCompactInt();
                }
                int start = ra.getPosition();
                if (typeOrd == PropertiesUtil.Type.ARRAY.ordinal()) {
                    putArray(out, up, ra, name, size, reportWarnings);
                } else {
                    String value = readValue(up, ra, typeOrd, structName, size, arrayFlag, name);
                    String key = keyName(name, arrayIndex, arrayFlag, typeOrd);
                    out.put(key, value);
                }
                int consumed = ra.getPosition() - start;
                if (consumed < size) {
                    ra.setPosition(start + size);
                } else if (consumed > size && size > 0) {
                    ra.setPosition(start + size);
                }
            }
        } catch (Exception e) {
            if (!reportWarnings) {
                return out;
            }
            System.err.println(Json.object(
                    "type", "warning",
                    "message", "tagged property parsing stopped",
                    "object", typeHint,
                    "parsedCount", out.size(),
                    "error", e.getClass().getSimpleName() + ": " + Objects.toString(e.getMessage(), "")
            ));
        }
        return out;
    }

    private static void skipHasStack(RandomAccess ra, UnrealPackage.ExportEntry entry) {
        if (!getFlags(entry.getObjectFlags()).contains(HasStack)) {
            return;
        }
        ra.readCompactInt();
        ra.readCompactInt();
        ra.readLong();
        ra.readInt();
        ra.readCompactInt();
    }

    private static String keyName(String name, int arrayIndex, boolean arrayFlag, int typeOrd) {
        if (arrayFlag && typeOrd != PropertiesUtil.Type.BOOL.ordinal()) {
            return name + "(" + arrayIndex + ")";
        }
        if (INDEXED_ZERO.contains(name)) {
            return name + "(0)";
        }
        return name;
    }

    private static void putArray(
            Map<String, String> out,
            UnrealPackage up,
            RandomAccess ra,
            String name,
            int size,
            boolean reportWarnings
    ) {
        int start = ra.getPosition();
        int count = ra.readCompactInt();
        if (OBJECT_ARRAYS.contains(name)) {
            for (int i = 0; i < count && ra.getPosition() < start + size; i++) {
                out.put(name + "(" + i + ")", formatObject(up, ra.readCompactInt()));
            }
            return;
        }
        if (FLOAT_ARRAYS.contains(name)) {
            for (int i = 0; i < count && ra.getPosition() + 4 <= start + size; i++) {
                out.put(name + "(" + i + ")", String.format(Locale.US, "%f", ra.readFloat()));
            }
            return;
        }
        if (INT_ARRAYS.contains(name)) {
            for (int i = 0; i < count && ra.getPosition() + 4 <= start + size; i++) {
                out.put(name + "(" + i + ")", String.valueOf(ra.readInt()));
            }
            return;
        }
        int remaining = size - (ra.getPosition() - start);
        if (count <= 0 || remaining <= 0) {
            ra.setPosition(start + size);
            return;
        }
        int each = remaining / count;
        for (int i = 0; i < count; i++) {
            byte[] elem = new byte[Math.max(each, 0)];
            if (elem.length > 0) {
                ra.readFully(elem);
            }
            out.put(name + "(" + i + ")", formatArrayElement(up, name, elem, reportWarnings));
        }
        if (ra.getPosition() < start + size) {
            ra.setPosition(start + size);
        }
    }

    private static String formatArrayElement(UnrealPackage up, String name, byte[] elem, boolean reportWarnings) {
        if (elem.length == 8 && name.equalsIgnoreCase("ColorScale")) {
            RandomAccess ra = RandomAccess.randomAccess(ByteBuffer.wrap(elem), name, up.getFile().getCharset(), 0);
            float time = ra.readFloat();
            int b = ra.readUnsignedByte(), g = ra.readUnsignedByte(), r = ra.readUnsignedByte(), a = ra.readUnsignedByte();
            String color = String.format(Locale.US, "(B=%d,G=%d,R=%d,A=%d)", b, g, r, a);
            return String.format(Locale.US, "(RelativeTime=%f,Color=%s)", time, color);
        }
        if (elem.length == 8 && name.equalsIgnoreCase("SizeScale")) {
            RandomAccess ra = RandomAccess.randomAccess(ByteBuffer.wrap(elem), name, up.getFile().getCharset(), 0);
            return String.format(Locale.US, "(RelativeTime=%f,RelativeSize=%f)", ra.readFloat(), ra.readFloat());
        }
        if (elem.length == 16 && name.equalsIgnoreCase("VelocityScale")) {
            return formatTimedVector(up, elem, "RelativeVelocity");
        }
        if (elem.length == 16 && name.equalsIgnoreCase("RevolutionScale")) {
            return formatTimedVector(up, elem, "RelativeRevolution");
        }
        if (elem.length == 16 && name.equalsIgnoreCase("SpinScales")) {
            return formatTimedVector(up, elem, "RelativeSpinScale");
        }
        if (elem.length == 16 && name.equalsIgnoreCase("SizeScaleVector")) {
            return formatTimedVector(up, elem, "RelativeSize");
        }
        if (elem.length == 8 && name.equalsIgnoreCase("UVPanner")) {
            RandomAccess ra = RandomAccess.randomAccess(ByteBuffer.wrap(elem), name, up.getFile().getCharset(), 0);
            return String.format(Locale.US, "(RelativeTime=%f,Coordinate=%f)", ra.readFloat(), ra.readFloat());
        }
        if (elem.length == 8 && name.equalsIgnoreCase("DissolveScale")) {
            RandomAccess ra = RandomAccess.randomAccess(ByteBuffer.wrap(elem), name, up.getFile().getCharset(), 0);
            return String.format(Locale.US, "(RelativeTime=%f,Threshold=%f)", ra.readFloat(), ra.readFloat());
        }
        if (elem.length == 16 && name.equalsIgnoreCase("CollisionPlanes")) {
            RandomAccess ra = RandomAccess.randomAccess(ByteBuffer.wrap(elem), name, up.getFile().getCharset(), 0);
            float x = ra.readFloat(), y = ra.readFloat(), z = ra.readFloat(), w = ra.readFloat();
            return String.format(Locale.US, "(W=%f,X=%f,Y=%f,Z=%f)", w, x, y, z);
        }
        if (elem.length == 32 && name.equalsIgnoreCase("ControlPoints")) {
            RandomAccess ra = RandomAccess.randomAccess(ByteBuffer.wrap(elem), name, up.getFile().getCharset(), 0);
            String oscillation = formatVector(ra.readFloat(), ra.readFloat(), ra.readFloat());
            float frequency = ra.readFloat();
            float ratio = ra.readFloat();
            String pivot = formatVector(ra.readFloat(), ra.readFloat(), ra.readFloat());
            return String.format(Locale.US,
                    "(oscillationRange=%s,Frequency=%f,locationratio=%f,pivotLocation=%s)",
                    oscillation, frequency, ratio, pivot);
        }
        if (elem.length >= 8 && name.equalsIgnoreCase("BeamEndPoints")) {
            Map<String, String> beam = readTagged(up, elem, "ParticleBeamEndPoint", null, reportWarnings);
            return beam.isEmpty() ? "()" : formatInline(beam);
        }
        Map<String, String> nested = readTagged(up, elem, name, null, reportWarnings);
        if (!nested.isEmpty()) {
            return formatInline(nested);
        }
        if (reportWarnings) {
            System.err.println(Json.object(
                    "type", "warning",
                    "message", "unsupported array element: " + name + " (" + elem.length + " bytes)",
                    "property", name,
                    "size", elem.length
            ));
        }
        return "() /* unsupported " + name + " element, " + elem.length + " bytes */";
    }

    private static String formatTimedVector(UnrealPackage up, byte[] elem, String valueName) {
        RandomAccess ra = RandomAccess.randomAccess(ByteBuffer.wrap(elem), valueName, up.getFile().getCharset(), 0);
        float time = ra.readFloat();
        String vector = formatVector(ra.readFloat(), ra.readFloat(), ra.readFloat());
        return String.format(Locale.US, "(RelativeTime=%f,%s=%s)", time, valueName, vector);
    }

    private static String formatInline(Map<String, String> nested) {
        if (nested.containsKey("Min") || nested.containsKey("Max")) {
            return formatRange(parseFloat(nested.get("Min")), parseFloat(nested.get("Max")));
        }
        StringBuilder sb = new StringBuilder("(");
        boolean first = true;
        for (Map.Entry<String, String> e : nested.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.append(')').toString();
    }

    private static float parseFloat(String text) {
        if (text == null || text.isBlank()) {
            return 0f;
        }
        try {
            return Float.parseFloat(text);
        } catch (NumberFormatException e) {
            return 0f;
        }
    }

    private static int readSize(int sizeType, RandomAccess ra) {
        return switch (sizeType) {
            case 0 -> 1;
            case 1 -> 2;
            case 2 -> 4;
            case 3 -> 12;
            case 4 -> 16;
            case 5 -> ra.readUnsignedByte();
            case 6 -> ra.readUnsignedShort();
            case 7 -> ra.readInt();
            default -> 0;
        };
    }

    private static String readValue(UnrealPackage up, RandomAccess ra, int typeOrd, String structName, int size, boolean arrayFlag, String propName) {
        PropertiesUtil.Type type = typeOrd >= 0 && typeOrd < PropertiesUtil.Type.values().length
                ? PropertiesUtil.Type.values()[typeOrd]
                : PropertiesUtil.Type.NONE;
        return switch (type) {
            case BOOL -> arrayFlag ? "True" : "False";
            case BYTE -> formatByte(propName, ra.readUnsignedByte());
            case INT -> String.valueOf(ra.readInt());
            case FLOAT -> String.format(Locale.US, "%f", ra.readFloat());
            case STR -> "\"" + nullToEmpty(ra.readLine()) + "\"";
            case NAME -> "\"" + nullToEmpty(up.nameReference(ra.readCompactInt())) + "\"";
            case OBJECT, _CLASS -> formatObject(up, ra.readCompactInt());
            case STRUCT -> formatStruct(up, ra, structName, size);
            default -> "/* type " + type + " */";
        };
    }

    private static String formatByte(String propName, int value) {
        String[] names = switch (propName) {
            case "DrawStyle" -> new String[]{
                    "PTDS_Regular", "PTDS_AlphaBlend", "PTDS_Modulated", "PTDS_Translucent",
                    "PTDS_AlphaModulate_MightNotFogCorrectly", "PTDS_Darken", "PTDS_Brighten", "PTDS_Highlight"
            };
            case "CoordinateSystem" -> new String[]{"PTCS_Independent", "PTCS_Relative", "PTCS_Absolute"};
            case "UseRotationFrom" -> new String[]{"PTRS_None", "PTRS_Actor", "PTRS_Offset", "PTRS_Normal"};
            case "StartLocationShape" -> new String[]{"PTLS_Box", "PTLS_Sphere", "PTLS_Polar", "PTLS_All"};
            case "UseDirectionAs" -> new String[]{
                    "PTDU_None", "PTDU_Up", "PTDU_Right", "PTDU_Forward", "PTDU_Normal",
                    "PTDU_UpAndNormal", "PTDU_RightAndNormal", "PTDU_Scale"
            };
            case "GetVelocityDirectionFrom" -> new String[]{
                    "PTVD_None", "PTVD_StartPositionAndOwner", "PTVD_OwnerAndStartPosition", "PTVD_AddRadial"
            };
            case "DetermineEndPointBy" -> new String[]{
                    "PTEP_Velocity", "PTEP_Distance", "PTEP_Offset", "PTEP_Actor",
                    "PTEP_TraceOffset", "PTEP_OffsetAsAbsolute", "PTEP_DynamicDistance"
            };
            case "TrailShadeType" -> new String[]{"PTTST_None", "PTTST_RandomNormal", "PTTST_Fixed"};
            case "MeshSpawning" -> new String[]{"PTMS_None", "PTMS_Linear", "PTMS_Random"};
            case "TrailLocation" -> new String[]{"PTTL_FollowOwner", "PTTL_FollowLocal"};
            default -> null;
        };
        if (names != null && value >= 0 && value < names.length) {
            return names[value];
        }
        return String.valueOf(value);
    }

    private static String formatStruct(UnrealPackage up, RandomAccess ra, String structName, int size) {
        int start = ra.getPosition();
        if (structName != null) {
            String simple = shortName(structName).toLowerCase(Locale.ROOT);
            if (simple.equals("vector") && size == 12) {
                return formatVector(ra.readFloat(), ra.readFloat(), ra.readFloat());
            }
            if (simple.equals("rotator") && size == 12) {
                return String.format(Locale.US, "(Pitch=%d,Yaw=%d,Roll=%d)", ra.readInt(), ra.readInt(), ra.readInt());
            }
            if (simple.equals("color") && size == 4) {
                int b = ra.readUnsignedByte(), g = ra.readUnsignedByte(), r = ra.readUnsignedByte(), a = ra.readUnsignedByte();
                return String.format(Locale.US, "(B=%d,G=%d,R=%d,A=%d)", b, g, r, a);
            }
            if (simple.equals("range") && size == 8) {
                return formatRange(ra.readFloat(), ra.readFloat());
            }
            if (simple.equals("rangevector") && size == 24) {
                return formatRangeVector(
                        formatRange(ra.readFloat(), ra.readFloat()),
                        formatRange(ra.readFloat(), ra.readFloat()),
                        formatRange(ra.readFloat(), ra.readFloat())
                );
            }
        }
        ra.setPosition(start);
        byte[] payload = new byte[Math.max(size, 0)];
        if (payload.length > 0) {
            ra.readFully(payload);
        }
        Map<String, String> nested = readTagged(up, payload, structName == null ? "Struct" : structName, null);
        if (nested.isEmpty()) {
            return "()";
        }
        return formatInline(nested);
    }

    private static String formatRangeVector(String x, String y, String z) {
        return "(X=" + x + ",Y=" + y + ",Z=" + z + ")";
    }

    private static String formatRange(float min, float max) {
        return String.format(Locale.US, "(Min=%f,Max=%f)", min, max);
    }

    private static String formatObject(UnrealPackage up, int ref) {
        UnrealPackage.Entry<?> entry = up.objectReference(ref);
        if (entry == null) {
            return "None";
        }
        if (entry instanceof UnrealPackage.ImportEntry imp) {
            return shortName(imp.getClassName().getName()) + "'" + imp.getObjectFullName() + "'";
        }
        if (entry instanceof UnrealPackage.ExportEntry exp) {
            return shortName(safeClass(exp)) + "'" + exp.getObjectName().getName() + "'";
        }
        return "None";
    }

    private static String formatVector(float x, float y, float z) {
        return String.format(Locale.US, "(X=%f,Y=%f,Z=%f)", x, y, z);
    }

    private static String referenceObjectName(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        int lastQuote = value.lastIndexOf('\'');
        int firstQuote = value.indexOf('\'');
        String name = firstQuote >= 0 && lastQuote > firstQuote
                ? value.substring(firstQuote + 1, lastQuote)
                : value;
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(dot + 1) : name;
    }

    private static String nullToEmpty(String text) {
        return text == null ? "" : text;
    }

    static String safeClass(UnrealPackage.ExportEntry entry) {
        try {
            return entry.getFullClassName();
        } catch (Exception e) {
            return "Unknown";
        }
    }

    static String safeSuper(UnrealPackage.ExportEntry entry) {
        try {
            UnrealPackage.Entry<?> parent = entry.getObjectSuperClass();
            return parent == null ? null : parent.getObjectFullName();
        } catch (Exception e) {
            return null;
        }
    }

    static String shortName(String name) {
        if (name == null) {
            return "Object";
        }
        int dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(dot + 1);
    }

    /** L2pe-style dump when serializer templates are available. */
    static final class L2peStyle {
        private L2peStyle() {
        }

        static CharSequence decompileProperties(Object object, UnrealSerializerFactory objectFactory, int indent) {
            var properties = new ArrayList<CharSequence>();
            UnrealPackage.ExportEntry e = object.entry;
            UnrealPackage up = e.getUnrealPackage();
            List props = new ArrayList<>(object.properties);
            removeDefaults(props, e.getObjectClass() == null
                    ? e.getObjectSuperClass().getObjectFullName()
                    : e.getFullClassName(), objectFactory, up);

            for (java.lang.Object rawProp : props) {
                L2Property property = (L2Property) rawProp;
                StringBuilder sb = new StringBuilder();
                Property template = property.getTemplate();
                for (int i = 0; i < template.arrayDimension; i++) {
                    java.lang.Object obj = property.getAt(i);
                    if (template instanceof StructProperty && (obj == null || ((List) obj).isEmpty())) {
                        continue;
                    }
                    if (i > 0) {
                        sb.append(newLine(indent));
                    }
                    if (template instanceof ByteProperty) {
                        sb.append(property.getName());
                        if (template.arrayDimension > 1) {
                            sb.append("(").append(i).append(")");
                        }
                        sb.append("=");
                        if (((ByteProperty) template).enumType != null) {
                            Enum en = ((ByteProperty) template).enumType;
                            sb.append(en.values[(Integer) obj]);
                        } else {
                            sb.append(obj);
                        }
                    } else if (template instanceof IntProperty || template instanceof BoolProperty) {
                        sb.append(property.getName());
                        if (template.arrayDimension > 1) {
                            sb.append("(").append(i).append(")");
                        }
                        sb.append("=").append(obj);
                    } else if (template instanceof FloatProperty) {
                        sb.append(property.getName());
                        if (template.arrayDimension > 1) {
                            sb.append("(").append(i).append(")");
                        }
                        sb.append("=").append(String.format(Locale.US, "%f", (Float) obj));
                    } else if (template instanceof ObjectProperty) {
                        UnrealPackage.Entry entry = up.objectReference((Integer) obj);
                        if (needExport(entry, template)) {
                            properties.add(toT3d(instantiate((UnrealPackage.ExportEntry) entry, objectFactory), objectFactory, indent));
                        }
                        sb.append(property.getName());
                        if (template.arrayDimension > 1) {
                            sb.append("(").append(i).append(")");
                        }
                        sb.append("=").append(formatRef(entry));
                    } else if (template instanceof NameProperty) {
                        sb.append(property.getName());
                        if (template.arrayDimension > 1) {
                            sb.append("(").append(i).append(")");
                        }
                        sb.append("=\"").append(up.nameReference((Integer) obj)).append("\"");
                    } else if (template instanceof ArrayProperty) {
                        ArrayProperty arrayProperty = (ArrayProperty) property.getTemplate();
                        Property innerProperty = arrayProperty.inner;
                        L2Property fakeProperty = new L2Property(innerProperty);
                        List<java.lang.Object> list = (List<java.lang.Object>) obj;
                        for (int j = 0; j < list.size(); j++) {
                            java.lang.Object innerObj = list.get(j);
                            if (innerProperty instanceof ObjectProperty) {
                                UnrealPackage.Entry entry = up.objectReference((Integer) innerObj);
                                if (needExport(entry, innerProperty)) {
                                    properties.add(toT3d(instantiate((UnrealPackage.ExportEntry) entry, objectFactory), objectFactory, indent));
                                }
                            }
                            fakeProperty.putAt(0, innerObj);
                            if (j > 0) {
                                sb.append(newLine(indent));
                            }
                            sb.append(property.getName()).append("(").append(j).append(")=")
                                    .append(inlineProperty(fakeProperty, up, objectFactory, true));
                        }
                    } else if (template instanceof StructProperty) {
                        sb.append(property.getName());
                        if (template.arrayDimension > 1) {
                            sb.append("(").append(i).append(")");
                        }
                        sb.append("=").append(inlineStruct((List) obj, up, objectFactory));
                    } else if (template instanceof StrProperty) {
                        sb.append(property.getName());
                        if (template.arrayDimension > 1) {
                            sb.append("(").append(i).append(")");
                        }
                        sb.append("=\"").append(Objects.toString(obj)).append("\"");
                    }
                }
                properties.add(sb);
            }
            return String.join(newLine(indent).toString(), properties);
        }

        static CharSequence toT3d(Object object, UnrealSerializerFactory objectFactory, int indent) {
            StringBuilder sb = new StringBuilder();
            sb.append("Begin Object");
            sb.append(" Class=").append(shortName(object.entry.getObjectClass().getObjectName().getName()));
            sb.append(" Name=").append(object.entry.getObjectName().getName());
            sb.append(newLine(indent + 1)).append(decompileProperties(object, objectFactory, indent + 1));
            sb.append(newLine(indent)).append("End Object");
            return sb;
        }

        private static Object instantiate(UnrealPackage.ExportEntry entry, UnrealSerializerFactory objectFactory) {
            return objectFactory.getOrCreateObject(entry);
        }

        private static CharSequence inlineProperty(L2Property property, UnrealPackage up, UnrealSerializerFactory objectFactory, boolean valueOnly) {
            StringBuilder sb = new StringBuilder();
            Property template = property.getTemplate();
            for (int i = 0; i < template.arrayDimension; i++) {
                if (!valueOnly) {
                    sb.append(property.getName());
                    if (template.arrayDimension > 1) {
                        sb.append("(").append(i).append(")");
                    }
                    sb.append("=");
                }
                java.lang.Object object = property.getAt(i);
                if (template instanceof ByteProperty) {
                    if (((ByteProperty) template).enumType != null) {
                        Enum en = ((ByteProperty) template).enumType;
                        sb.append(en.values[(Integer) object]);
                    } else {
                        sb.append(object);
                    }
                } else if (template instanceof IntProperty || template instanceof BoolProperty) {
                    sb.append(object);
                } else if (template instanceof FloatProperty) {
                    sb.append(String.format(Locale.US, "%f", (Float) object));
                } else if (template instanceof ObjectProperty) {
                    sb.append(formatRef(up.objectReference((Integer) object)));
                } else if (template instanceof NameProperty) {
                    sb.append("\"").append(up.nameReference((Integer) object)).append("\"");
                } else if (template instanceof StructProperty) {
                    sb.append(object == null ? "None" : inlineStruct((List) object, up, objectFactory));
                } else if (template instanceof StrProperty) {
                    sb.append("\"").append(Objects.toString(object)).append("\"");
                }
                if (i != template.arrayDimension - 1) {
                    sb.append(",");
                }
            }
            return sb;
        }

        private static CharSequence inlineStruct(List struct, UnrealPackage up, UnrealSerializerFactory objectFactory) {
            List<String> parts = new ArrayList<>();
            for (java.lang.Object p : struct) {
                parts.add(inlineProperty((L2Property) p, up, objectFactory, false).toString());
            }
            return "(" + String.join(",", parts) + ")";
        }

        private static boolean needExport(UnrealPackage.Entry entry, Property template) {
            return entry instanceof UnrealPackage.ExportEntry
                    && (Property.CPF.getFlags(template.propertyFlags).contains(Property.CPF.ExportObject)
                    || Property.CPF.getFlags(template.propertyFlags).contains(Property.CPF.EditInlineNotify));
        }

        private static String formatRef(UnrealPackage.Entry entry) {
            if (entry == null) {
                return "None";
            }
            if (entry instanceof UnrealPackage.ImportEntry imp) {
                return shortName(imp.getClassName().getName()) + "'" + entry.getObjectFullName() + "'";
            }
            if (entry instanceof UnrealPackage.ExportEntry exp) {
                String clazz = exp.getObjectClass() == null ? "Class" : exp.getObjectClass().getObjectName().getName();
                return clazz + "'" + exp.getObjectName().getName() + "'";
            }
            return "None";
        }

        private static CharSequence newLine(int indent) {
            return "\r\n" + "     ".repeat(indent);
        }
    }
}
