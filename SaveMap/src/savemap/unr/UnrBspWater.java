package savemap.unr;

import savemap.HouseInspect;
import savemap.MapExport;
import savemap.MapImport;
import savemap.MapPackage;
import savemap.PackageCrypt;
import savemap.PackageReader;
import savemap.square.JsonText;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Recognizes the authored BSP ocean Shader graph without reducing it to base1.
 *
 * Supported profile (classes and operations, not object/map names):
 * Shader -> reflection(CO_Add_With_Mask_Modulation)
 *   -> TexOscillator0 + com(CO_Add)
 *      -> ocn_s(CO_Multiply: TexOscillatorTriggered * TexOscillator0) + base.
 * The triggered oscillator feeds the fixed TexRotator. The two animated ocean
 * inputs share one 20-frame UTexture.AnimNext chain. Other Combiner graphs are
 * deliberately left to their existing material path instead of being guessed
 * as this ocean profile.
 */
public final class UnrBspWater {
    private static final float EPSILON = 0.0001f;
    private final Path clientRoot;
    private final Map<String, LoadedPackage> packages = new HashMap<>();
    private final Map<String, Descriptor> descriptors = new HashMap<>();

    public UnrBspWater(Path clientRoot) {
        this.clientRoot = clientRoot;
    }

    public Descriptor forMaterial(MapPackage owner, Integer materialRef) {
        if (owner == null || materialRef == null || materialRef == 0) {
            return null;
        }
        String key = owner.sourceName + "#" + materialRef;
        if (descriptors.containsKey(key)) {
            return descriptors.get(key);
        }
        Descriptor descriptor = recognize(owner, materialRef);
        descriptors.put(key, descriptor);
        return descriptor;
    }

    private Descriptor recognize(MapPackage owner, int materialRef) {
        ObjectRef shader = resolve(owner, materialRef);
        if (shader == null || !shader.isClass("Shader")) {
            return null;
        }
        UnrObjectProperties shaderProps = shader.properties();
        // Unreal serializes only non-default Shader properties here. The class
        // defaults are ModulateStaticLighting2X=true and OB_Normal.
        if (!bool(shaderProps, "ModulateStaticLighting2X", true)
                || integer(shaderProps, "OutputBlending", 0) != 0) {
            return null;
        }
        ObjectRef reflection = linked(shader, shaderProps, "Diffuse");
        ObjectRef opacity = linked(shader, shaderProps, "Opacity");
        if (reflection == null || opacity == null || !reflection.isClass("Combiner")
                || !combiner(reflection, 6, 1)) {
            return null;
        }

        UnrObjectProperties reflectionProps = reflection.properties();
        ObjectRef oscillator0 = linked(reflection, reflectionProps, "Material1");
        ObjectRef com = linked(reflection, reflectionProps, "Material2");
        if (oscillator0 == null || com == null || !oscillator0.isClass("TexOscillator")
                || !com.isClass("Combiner") || !combiner(com, 3, 1)
                || !standardOscillator(oscillator0)) {
            return null;
        }

        UnrObjectProperties comProps = com.properties();
        ObjectRef ocnS = linked(com, comProps, "Material1");
        ObjectRef base = linked(com, comProps, "Material2");
        if (ocnS == null || base == null || !base.isClass("Texture")
                || !opacity.key().equals(base.key())
                || !ocnS.isClass("Combiner") || !combiner(ocnS, 2, 0)) {
            return null;
        }

        UnrObjectProperties ocnSProps = ocnS.properties();
        ObjectRef triggered = linked(ocnS, ocnSProps, "Material1");
        ObjectRef secondOscillator = linked(ocnS, ocnSProps, "Material2");
        if (triggered == null || secondOscillator == null
                || !triggered.isClass("TexOscillatorTriggered")
                || !secondOscillator.key().equals(oscillator0.key())
                || !triggeredOscillator(triggered)) {
            return null;
        }

        ObjectRef rotator = linked(triggered, triggered.properties(), "Material");
        if (rotator == null || !rotator.isClass("TexRotator")
                || integer(rotator.properties(), "TexRotationType", 0) != 0) {
            return null;
        }
        int yaw = rotatorYaw(rotator);
        if (yaw != 4096) {
            return null;
        }

        ObjectRef oceanRoot = linked(oscillator0, oscillator0.properties(), "Material");
        ObjectRef rotatedOcean = linked(rotator, rotator.properties(), "Material");
        if (oceanRoot == null || rotatedOcean == null || !oceanRoot.isClass("Texture")
                || !oceanRoot.key().equals(rotatedOcean.key())) {
            return null;
        }
        String oceanGroup = authoredGroup(oscillator0.owner.map,
                property(oscillator0.properties(), "Material").objectRef);
        String baseGroup = authoredGroup(com.owner.map,
                property(comProps, "Material2").objectRef);
        if (oceanGroup == null || oceanGroup.isEmpty() || !oceanGroup.equals(baseGroup)) {
            return null;
        }

        List<ObjectRef> frameObjects = animNextChain(oceanRoot);
        if (frameObjects == null || frameObjects.size() != 20) {
            return null;
        }
        List<String> frames = new ArrayList<>();
        for (ObjectRef frame : frameObjects) {
            if (!oceanRoot.owner.packageName().equals(frame.owner.packageName())) {
                return null;
            }
            frames.add(frame.fullReference());
        }

        UnrObjectProperties oceanProps = oceanRoot.properties();
        Descriptor result = new Descriptor();
        result.sourceMaterial = authoredFullReference(owner, materialRef);
        result.baseTextureReference = authoredFullReference(com.owner.map,
                property(comProps, "Material2").objectRef);
        result.baseTexturePackage = base.owner.packageName();
        result.baseTexture = base.objectName();
        result.oceanAtlas = oceanRoot.owner.packageName() + "/" + oceanGroup + "/ocean_atlas.png";
        result.oceanFrames = frames;
        result.sourceMinFrameRate = number(oceanProps, "MinFrameRate", 0f);
        result.sourceMaxFrameRate = number(oceanProps, "MaxFrameRate", 0f);
        result.frameRate = result.sourceMaxFrameRate > 0f ? result.sourceMaxFrameRate : 9f;
        result.outputBlending = "OB_Normal";
        result.twoSided = bool(shaderProps, "TwoSided", false);
        result.zWrite = bool(shaderProps, "ZWrite", false);
        result.alphaTest = bool(shaderProps, "AlphaTest", false);
        result.alphaRef = integer(shaderProps, "AlphaRef", 0);
        result.modulateStaticLighting2X = true;
        result.rotatorYaw = yaw;
        result.oscillator0 = oscillatorDescription(oscillator0, false);
        result.triggeredOscillator = oscillatorDescription(triggered, true);
        return result;
    }

    private static boolean combiner(ObjectRef object, int combine, int alpha) {
        UnrObjectProperties props = object.properties();
        return integer(props, "CombineOperation", -1) == combine
                && integer(props, "AlphaOperation", 0) == alpha;
    }

    private static boolean standardOscillator(ObjectRef object) {
        UnrObjectProperties props = object.properties();
        return integer(props, "UOscillationType", 0) == 0
                && integer(props, "VOscillationType", 0) == 0
                && close(number(props, "UOscillationRate", 0f), 0.1f)
                && close(number(props, "VOscillationRate", 0f), 0.1f)
                && close(number(props, "UOscillationPhase", 0f), 0.1f)
                && close(number(props, "VOscillationPhase", 0f), 0.1f)
                && close(number(props, "UOscillationAmplitude", 0f), 0.05f)
                && close(number(props, "VOscillationAmplitude", 0f), 0.05f);
    }

    private static boolean triggeredOscillator(ObjectRef object) {
        UnrObjectProperties props = object.properties();
        return integer(props, "VOscillationType", 0) == 0
                && close(number(props, "UOscillationRate", 0f), 0f)
                && close(number(props, "UOscillationAmplitude", 0f), 0f)
                && close(number(props, "VOscillationRate", 0f), 0.05f)
                && close(number(props, "VOscillationPhase", 0f), 0.3f)
                && close(number(props, "VOscillationAmplitude", 0f), 0.05f)
                && close(number(props, "StopAfterPeriod", 0.05f), 0.05f);
    }

    private static Map<String, Object> oscillatorDescription(ObjectRef object, boolean triggered) {
        UnrObjectProperties props = object.properties();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("uType", integer(props, "UOscillationType", 0));
        result.put("vType", integer(props, "VOscillationType", 0));
        result.put("uRate", number(props, "UOscillationRate", 0f));
        result.put("vRate", number(props, "VOscillationRate", 0f));
        result.put("uPhase", number(props, "UOscillationPhase", 0f));
        result.put("vPhase", number(props, "VOscillationPhase", 0f));
        result.put("uAmplitude", number(props, "UOscillationAmplitude", 0f));
        result.put("vAmplitude", number(props, "VOscillationAmplitude", 0f));
        if (triggered) {
            result.put("stopAfterPeriod", number(props, "StopAfterPeriod", 0.05f));
        }
        return result;
    }

    private List<ObjectRef> animNextChain(ObjectRef root) {
        List<ObjectRef> result = new ArrayList<>();
        Set<String> visited = new LinkedHashSet<>();
        ObjectRef current = root;
        for (int guard = 0; guard < 256 && current != null; guard++) {
            if (!current.isClass("Texture")) {
                return null;
            }
            String key = current.key();
            if (!visited.add(key)) {
                return root.key().equals(key) && result.size() > 1 ? result : null;
            }
            result.add(current);
            UnrProperty next = property(current.properties(), "AnimNext");
            if (next == null || next.objectRef == null || next.objectRef == 0) {
                return result.size() > 1 ? result : null;
            }
            current = resolve(current.owner.map, next.objectRef);
        }
        return null;
    }

    private ObjectRef linked(ObjectRef owner, UnrObjectProperties props, String name) {
        UnrProperty property = property(props, name);
        return property == null ? null : resolve(owner.owner.map, property.objectRef);
    }

    private ObjectRef resolve(MapPackage owner, Integer ref) {
        if (owner == null || ref == null || ref == 0) {
            return null;
        }
        if (ref > 0) {
            if (ref > owner.exports.size()) {
                return null;
            }
            return new ObjectRef(new LoadedPackage(owner, null), owner.exports.get(ref - 1));
        }
        int importIndex = -ref - 1;
        if (importIndex >= owner.imports.size()) {
            return null;
        }
        MapImport imported = owner.imports.get(importIndex);
        String packageName = packageName(owner, imported);
        LoadedPackage pkg = openPackage(packageName);
        String wanted = imported.objectText == null ? "" : imported.objectText;
        String withoutPackage = wanted;
        String prefix = packageName + ".";
        if (withoutPackage.regionMatches(true, 0, prefix, 0, prefix.length())) {
            withoutPackage = withoutPackage.substring(prefix.length());
        }
        if (pkg != null) {
            String shortName = wanted.substring(wanted.lastIndexOf('.') + 1);
            for (MapExport candidate : pkg.map.exports) {
                String actual = candidate.objectText == null
                        ? pkg.map.nameText(candidate.objectName) : candidate.objectText;
                if (actual.equalsIgnoreCase(wanted) || actual.equalsIgnoreCase(withoutPackage)
                        || pkg.map.nameText(candidate.objectName).equalsIgnoreCase(shortName)) {
                    return new ObjectRef(pkg, candidate);
                }
            }
            return null;
        }

        String shortName = wanted.substring(wanted.lastIndexOf('.') + 1);
        for (MapExport candidate : owner.exports) {
            String actual = candidate.objectText == null
                    ? owner.nameText(candidate.objectName) : candidate.objectText;
            if (actual.equalsIgnoreCase(wanted) || actual.equalsIgnoreCase(withoutPackage)
                    || actual.equalsIgnoreCase(shortName)) {
                return new ObjectRef(new LoadedPackage(owner, null), candidate);
            }
        }
        return null;
    }

    private LoadedPackage openPackage(String packageName) {
        if (packageName == null || packageName.isEmpty() || clientRoot == null) {
            return null;
        }
        String key = packageName.toLowerCase(Locale.ROOT);
        if (packages.containsKey(key)) {
            return packages.get(key);
        }
        LoadedPackage loaded = null;
        Path file = findPackage(packageName);
        if (file != null) {
            try {
                byte[] source = Files.readAllBytes(file);
                PackageCrypt crypt = PackageCrypt.open(source, file.getFileName().toString());
                loaded = new LoadedPackage(PackageReader.read(
                        crypt.decode(source), file.getFileName().toString()), file);
            } catch (Exception ex) {
                System.err.println("BSP_WATER_WARNING " + packageName + ": " + ex.getMessage());
            }
        }
        packages.put(key, loaded);
        return loaded;
    }

    private Path findPackage(String packageName) {
        String[] directories = {"Textures", "SysTextures", "StaticMeshes"};
        String[] extensions = {".utx", ".usx"};
        for (String directory : directories) {
            Path folder = clientRoot.resolve(directory);
            if (!Files.isDirectory(folder)) {
                continue;
            }
            for (String extension : extensions) {
                Path direct = folder.resolve(packageName + extension);
                if (Files.isRegularFile(direct)) {
                    return direct;
                }
            }
            try (var files = Files.list(folder)) {
                Path match = files.filter(path -> {
                    String file = path.getFileName().toString();
                    int dot = file.lastIndexOf('.');
                    String stem = dot >= 0 ? file.substring(0, dot) : file;
                    return stem.equalsIgnoreCase(packageName);
                }).findFirst().orElse(null);
                if (match != null) {
                    return match;
                }
            } catch (Exception ex) {
                System.err.println("BSP_WATER_WARNING cannot scan " + folder + ": " + ex.getMessage());
            }
        }
        return null;
    }

    private static String authoredFullReference(MapPackage owner, int ref) {
        if (ref > 0 && ref <= owner.exports.size()) {
            MapExport object = owner.exports.get(ref - 1);
            String text = object.objectText == null ? owner.nameText(object.objectName) : object.objectText;
            if (text == null) {
                return "";
            }
            String source = owner.sourceName == null ? "" : owner.sourceName;
            int extension = source.lastIndexOf('.');
            String pkg = extension > 0 ? source.substring(0, extension) : source;
            return !pkg.isEmpty() && !text.regionMatches(true, 0, pkg + ".", 0, pkg.length() + 1)
                    ? pkg + "." + text : text;
        }
        if (ref >= 0 || -ref > owner.imports.size()) {
            return "";
        }
        MapImport imported = owner.imports.get(-ref - 1);
        String pkg = packageName(owner, imported);
        String object = imported.objectText == null ? "" : imported.objectText;
        return object.regionMatches(true, 0, pkg + ".", 0, pkg.length() + 1)
                ? object : pkg + "." + object;
    }

    private static String authoredGroup(MapPackage owner, Integer ref) {
        String full = authoredFullReference(owner, ref == null ? 0 : ref);
        if (full.isEmpty()) {
            return "";
        }
        int last = full.lastIndexOf('.');
        if (last <= 0) {
            return "";
        }
        String qualified = full.substring(0, last);
        int first = qualified.indexOf('.');
        return first >= 0 && first + 1 < qualified.length()
                ? qualified.substring(first + 1) : "";
    }

    private static int rotatorYaw(ObjectRef object) {
        UnrProperty rotation = property(object.properties(), "Rotation");
        if (rotation == null || rotation.size < 12
                || rotation.dataAt < 0 || rotation.dataAt + 12 > object.export.body.length) {
            return Integer.MIN_VALUE;
        }
        byte[] body = object.export.body;
        // Unreal Rotator is serialized as Pitch, Yaw, Roll.
        int at = rotation.dataAt + 4;
        return (body[at] & 255) | ((body[at + 1] & 255) << 8)
                | ((body[at + 2] & 255) << 16) | ((body[at + 3] & 255) << 24);
    }

    private static String packageName(MapPackage map, MapImport imported) {
        MapImport current = imported;
        for (int guard = 0; guard < 8 && current.outerRef < 0
                && -current.outerRef <= map.imports.size(); guard++) {
            MapImport outer = map.imports.get(-current.outerRef - 1);
            String cls = outer.classFullName == null ? "" : outer.classFullName;
            int dot = cls.lastIndexOf('.');
            String shortClass = dot >= 0 ? cls.substring(dot + 1) : cls;
            if ("Package".equals(shortClass)) {
                return topLevelPackage(outer.objectText);
            }
            current = outer;
        }
        return topLevelPackage(current.objectText);
    }

    private static String topLevelPackage(String name) {
        if (name == null) {
            return "";
        }
        int dot = name.indexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static UnrProperty property(UnrObjectProperties properties, String name) {
        for (UnrProperty property : properties.properties) {
            if (name.equals(property.name)) {
                return property;
            }
        }
        return null;
    }

    private static float number(UnrObjectProperties properties, String name, float fallback) {
        UnrProperty property = property(properties, name);
        return property == null || property.numericValue == null
                ? fallback : property.numericValue.floatValue();
    }

    private static int integer(UnrObjectProperties properties, String name, int fallback) {
        return Math.round(number(properties, name, fallback));
    }

    private static boolean bool(UnrObjectProperties properties, String name, boolean fallback) {
        UnrProperty property = property(properties, name);
        return property == null || property.boolValue == null ? fallback : property.boolValue;
    }

    private static boolean close(float a, float b) {
        return Math.abs(a - b) <= EPSILON;
    }

    private static String number(float value) {
        return String.format(Locale.US, "%.9g", value);
    }

    private static String bool(boolean value) {
        return value ? "true" : "false";
    }

    private static String mapJson(Map<String, Object> values) {
        StringBuilder out = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            if (!first) {
                out.append(',');
            }
            first = false;
            out.append('"').append(entry.getKey()).append("\":");
            Object value = entry.getValue();
            if (value instanceof Float || value instanceof Double) {
                out.append(number(((Number) value).floatValue()));
            } else if (value instanceof Number) {
                out.append(value);
            } else {
                out.append('"').append(JsonText.quote(String.valueOf(value))).append('"');
            }
        }
        return out.append('}').toString();
    }

    public static final class Descriptor {
        public String sourceMaterial;
        public String baseTextureReference;
        public String baseTexturePackage;
        public String baseTexture;
        public String oceanAtlas;
        public List<String> oceanFrames;
        public float frameRate;
        public float sourceMinFrameRate;
        public float sourceMaxFrameRate;
        public String outputBlending;
        public boolean twoSided;
        public boolean zWrite;
        public boolean alphaTest;
        public int alphaRef;
        public boolean modulateStaticLighting2X;
        public int rotatorYaw;
        public Map<String, Object> oscillator0;
        public Map<String, Object> triggeredOscillator;

        public String toJson() {
            StringBuilder out = new StringBuilder();
            out.append("{\"renderKind\":\"bspOcean\",\"sourceMaterial\":\"")
                    .append(JsonText.quote(sourceMaterial)).append("\",\"baseTextureReference\":\"")
                    .append(JsonText.quote(baseTextureReference)).append("\",\"baseTexturePackage\":\"")
                    .append(JsonText.quote(baseTexturePackage)).append("\",\"baseTexture\":\"")
                    .append(JsonText.quote(baseTexture)).append("\",\"oceanAtlas\":\"")
                    .append(JsonText.quote(oceanAtlas)).append("\",\"oceanFrames\":[");
            for (int i = 0; i < oceanFrames.size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                out.append('"').append(JsonText.quote(oceanFrames.get(i))).append('"');
            }
            out.append("],\"frameRate\":").append(number(frameRate))
                    .append(",\"sourceMinFrameRate\":").append(number(sourceMinFrameRate))
                    .append(",\"sourceMaxFrameRate\":").append(number(sourceMaxFrameRate))
                    .append(",\"outputBlending\":\"").append(JsonText.quote(outputBlending))
                    .append("\",\"twoSided\":").append(bool(twoSided))
                    .append(",\"zWrite\":").append(bool(zWrite))
                    .append(",\"alphaTest\":").append(bool(alphaTest))
                    .append(",\"alphaRef\":").append(alphaRef)
                    .append(",\"modulateStaticLighting2X\":").append(bool(modulateStaticLighting2X))
                    .append(",\"rotatorYaw\":").append(rotatorYaw)
                    .append(",\"oscillator0\":").append(mapJson(oscillator0))
                    .append(",\"triggeredOscillator\":").append(mapJson(triggeredOscillator))
                    .append('}');
            return out.toString();
        }
    }

    private static final class LoadedPackage {
        final MapPackage map;
        final Path file;

        LoadedPackage(MapPackage map, Path file) {
            this.map = map;
            this.file = file;
        }

        String packageName() {
            if (file != null) {
                String name = file.getFileName().toString();
                int dot = name.lastIndexOf('.');
                return dot >= 0 ? name.substring(0, dot) : name;
            }
            String name = map.sourceName == null ? "" : map.sourceName;
            int dot = name.lastIndexOf('.');
            return dot >= 0 ? name.substring(0, dot) : name;
        }
    }

    private static final class ObjectRef {
        final LoadedPackage owner;
        final MapExport export;

        ObjectRef(LoadedPackage owner, MapExport export) {
            this.owner = owner;
            this.export = export;
        }

        UnrObjectProperties properties() {
            return UnrPropertyReader.read(owner.map, export);
        }

        boolean isClass(String name) {
            return name.equals(HouseInspect.shortClass(export));
        }

        String objectName() {
            return owner.map.nameText(export.objectName);
        }

        String key() {
            return owner.packageName().toLowerCase(Locale.ROOT) + "#" + (export.index + 1);
        }

        String fullReference() {
            return owner.packageName() + "." + objectName();
        }
    }
}
