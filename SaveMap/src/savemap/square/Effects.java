package savemap.square;

import savemap.HouseInspect;
import savemap.MapExport;
import savemap.MapPackage;
import savemap.PackageCrypt;
import savemap.PackageReader;
import savemap.unr.UnrDefaultsRegistry;
import savemap.unr.UnrJson;
import savemap.unr.UnrObjectProperties;
import savemap.unr.UnrProperty;
import savemap.unr.UnrPropertyReader;
import savemap.unr.UnrTextureAnimations;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Original UNR Emitter actors with their serialized parts and tagged class defaults. */
public final class Effects implements Part {
    public static void main(String[] args) throws Exception {
        if (args.length != 10) {
            throw new IllegalArgumentException(
                    "usage: Effects <map.unr> <outDir> <minX minY minZ maxX maxY maxZ> <Core.u> <Engine.u>");
        }
        Path map = Path.of(args[0]);
        Path out = Path.of(args[1]);
        float[] box = new float[6];
        for (int i = 0; i < 6; i++) {
            box[i] = Float.parseFloat(args[i + 2]);
        }
        Files.createDirectories(out);
        new Effects().write(Job.create(map, out, box, null, null, null),
                UnrDefaultsRegistry.load(List.of(Path.of(args[8]), Path.of(args[9]))));
    }

    public Manifest write(Job job, UnrDefaultsRegistry defaults) throws Exception {
        byte[] source = Files.readAllBytes(job.map);
        PackageCrypt crypt = PackageCrypt.open(source, job.map.getFileName().toString());
        MapPackage map = PackageReader.read(crypt.decode(source), job.map.getFileName().toString());
        defaults.requireCompatible(map);
        UnrTextureAnimations textureAnimations = new UnrTextureAnimations(job.clientRoot);
        List<Map<String, Object>> actors = new ArrayList<>();
        int parts = 0;
        for (MapExport actor : map.exports) {
            if (!"Emitter".equals(HouseInspect.shortClass(actor))) {
                continue;
            }
            UnrObjectProperties parsed = UnrPropertyReader.read(map, actor);
            float[] location = vector(tag(parsed.properties, "Location"), new float[3]);
            if (!inside(location, job.box)) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("ref", actor.index + 1);
            row.put("name", map.nameText(actor.objectName));
            UnrProperty group = tag(parsed.properties, "Group");
            row.put("group", group == null || group.value == null ? "" : group.value);
            row.put("location", location);
            row.put("rotation", rotator(tag(parsed.properties, "Rotation")));
            row.put("rotEmitter", bool(tag(parsed.properties, "bRotEmitter"), false));
            row.put("rotPerSecond", rotator(tag(parsed.properties, "RotPerSecond")));
            row.put("sunAffect", bool(tag(parsed.properties, "bSunAffect"), false));
            row.put("sunAffectSerialized", tag(parsed.properties, "bSunAffect") != null);
            row.put("drawScale", number(tag(parsed.properties, "DrawScale"), 1f));
            row.put("drawScale3D", vector(tag(parsed.properties, "DrawScale3D"),
                    new float[] {1f, 1f, 1f}));
            List<Map<String, Object>> gameEventRows = new ArrayList<>();
            UnrProperty gameEvents = tag(parsed.properties, "L2GameEvent");
            if (gameEvents != null) {
                for (UnrObjectProperties element : gameEvents.arrayElements) {
                    UnrProperty eventId = tag(element.properties, "EventID");
                    UnrProperty eventCmd = tag(element.properties, "EventCmd");
                    Map<String, Object> eventRow = new LinkedHashMap<>();
                    eventRow.put("eventId", eventId == null || eventId.numericValue == null
                            ? 0 : eventId.numericValue.intValue());
                    eventRow.put("eventCmd", eventCmd == null || eventCmd.numericValue == null
                            ? 0 : eventCmd.numericValue.intValue());
                    gameEventRows.add(eventRow);
                }
            }
            row.put("l2GameEvents", gameEventRows);
            UnrProperty zoneRenderState = tag(parsed.properties, "ZoneRenderState");
            row.put("zoneRenderStates", zoneRenderState == null
                    ? new int[0] : UnrPropertyReader.readInt32Array(zoneRenderState));
            List<Map<String, Object>> partRows = new ArrayList<>();
            UnrProperty emitters = tag(parsed.properties, "Emitters");
            if (emitters != null) {
                for (int ref : emitters.arrayRefs) {
                    if (ref <= 0 || ref > map.exports.size()) {
                        throw new IllegalArgumentException(row.get("name") + " has invalid emitter ref " + ref);
                    }
                    MapExport part = map.exports.get(ref - 1);
                    String kind = HouseInspect.shortClass(part);
                    if (!"SpriteEmitter".equals(kind) && !"MeshEmitter".equals(kind)
                            && !"VertMeshEmitter".equals(kind)) {
                        System.out.println("SKIP unsupported " + row.get("name") + " part=" + ref + " class=" + kind);
                        continue;
                    }
                    partRows.add(part(map, part, kind, defaults, textureAnimations));
                    parts++;
                }
            }
            row.put("parts", partRows);
            actors.add(row);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("kind", "effects");
        root.put("format", 1);
        root.put("source", "UNR Engine.Emitter serialized values plus Engine.u tagged class defaults");
        root.put("coordinateSpace", "Unreal; Unity position=(y,z,x)/52.5");
        root.put("actors", actors);
        UnrJson.write(job.out.resolve("effects.json"), root);
        textureAnimations.printWarnings();
        System.out.printf(Locale.US, "emitters=%d parts=%d %s file=%s%n",
                actors.size(), parts, textureAnimations.summary(), job.out.resolve("effects.json"));
        return new Manifest("effects", "effects.json");
    }

    @Override
    public Manifest write(Job job) throws Exception {
        if (job.systemDir == null) {
            System.out.println("effects skipped: no client system directory");
            return null;
        }
        Path core = job.systemDir.resolve("Core.u");
        Path engine = job.systemDir.resolve("Engine.u");
        if (!Files.isRegularFile(core) || !Files.isRegularFile(engine)) {
            System.out.println("effects skipped: Core.u or Engine.u is missing");
            return null;
        }
        return write(job, UnrDefaultsRegistry.load(List.of(core, engine)));
    }

    private static Map<String, Object> part(MapPackage map, MapExport export, String kind,
            UnrDefaultsRegistry defaults, UnrTextureAnimations textureAnimations) {
        UnrObjectProperties parsed = UnrPropertyReader.read(map, export);
        UnrDefaultsRegistry.ObjectResolution resolved = defaults.resolve("Engine." + kind, parsed.properties);
        Tags tags = new Tags(map, parsed.properties, resolved);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("ClassName", kind);
        d.put("EmitterName", map.nameText(export.objectName));
        d.put("ParticleSlotName", tags.text("Name", map.nameText(export.objectName)));
        boolean vertMesh = "VertMeshEmitter".equals(kind);
        Tag staticMesh = tags.get(vertMesh ? "VertexMesh" : "StaticMesh");
        d.put("StaticMeshReference", tags.text(vertMesh ? "VertexMesh" : "StaticMesh", null));
        Tag texture = tags.get("Texture");
        boolean meshTexture = ("MeshEmitter".equals(kind) || vertMesh)
                && (texture == null || !texture.serialized);
        d.put("TextureReference", meshTexture ? null : tags.text("Texture", null));
        List<String> customMaterials = new ArrayList<>();
        Tag customMaterialTag = tags.get("CustomMaterials");
        if (customMaterialTag != null) {
            for (Integer ref : customMaterialTag.property.arrayRefs) {
                customMaterials.add(ref == null || ref == 0 ? null
                        : UnrPropertyReader.referenceText(customMaterialTag.owner, ref));
            }
        }
        d.put("CustomMaterials", customMaterials);
        d.put("TextureAnimations", vertMesh
                ? new ArrayList<>()
                : meshTexture
                        ? textureAnimations.forStaticMesh(map,
                                staticMesh == null ? null : staticMesh.property.objectRef)
                        : textureAnimations.forTexture(texture == null ? map : texture.owner,
                                texture == null ? null : texture.property.objectRef));
        d.put("MaxParticles", tags.integer("MaxParticles", 10));
        d.put("Opacity", tags.number("Opacity", 1f));
        d.put("WeatherRangeTime", tags.weatherRangeTime());
        d.put("DrawStyle", tags.enumeration("DrawStyle", new String[] {
                "PTDS_Regular", "PTDS_AlphaBlend", "PTDS_Modulated", "PTDS_Translucent",
                "PTDS_AlphaModulate_MightNotFogCorrectly", "PTDS_Darken", "PTDS_Brighten"}, "PTDS_Translucent"));
        d.put("CoordinateSystem", tags.enumeration("CoordinateSystem", new String[] {
                "PTCS_Independent", "PTCS_Relative", "PTCS_Absolute", "PTCS_RelativeRotation",
                "PTCS_Spray", "PTCS_RelativePosition", "PTCS_ScreenAbsolute", "PTCS_ScreenRelative"},
                "PTCS_Relative"));
        d.put("UseDirectionAs", tags.enumeration("UseDirectionAs", new String[] {
                "PTDU_None", "PTDU_Up", "PTDU_Right", "PTDU_Forward", "PTDU_Normal",
                "PTDU_UpAndNormal", "PTDU_RightAndNormal", "PTDU_Scale"}, "PTDU_None"));
        // Engine.USpriteEmitter @ 0x51C: 0=none, 1=light, 2=large refraction.
        // RefrUScale/RefrVScale @ 0x520/0x524; native CDO default is 0.06.
        d.put("Refraction", tags.integer("Refraction", 0));
        d.put("RefrUScale", tags.number("RefrUScale", 0.06f));
        d.put("RefrVScale", tags.number("RefrVScale", 0.06f));
        d.put("GetVelocityDirectionFrom", tags.enumeration("GetVelocityDirectionFrom", new String[] {
                "PTVD_None", "PTVD_StartPositionAndOwner", "PTVD_OwnerAndStartPosition", "PTVD_AddRadial"},
                "PTVD_None"));
        d.put("UseRotationFrom", tags.enumeration("UseRotationFrom", new String[] {
                "PTRS_None", "PTRS_Actor", "PTRS_Offset", "PTRS_Normal"}, "PTRS_None"));
        d.put("StartLocationShape", tags.enumeration("StartLocationShape", new String[] {
                "PTLS_Box", "PTLS_Sphere", "PTLS_Polar", "PTLS_All"}, "PTLS_Box"));
        String[] booleans = {"RenderTwoSided", "SpinParticles", "UniformSize", "UseSizeScale", "UseColorScale",
                "FadeIn", "FadeOut", "UseRandomSubdivision", "BlendBetweenSubdivisions", "UseRevolution",
                "UseRevolutionScale", "UseVelocityScale", "IndependentSprayAccel", "RespawnDeadParticles"};
        for (String name : booleans) {
            d.put(name, tags.bool(name, !"RespawnDeadParticles".equals(name) ? false : true));
        }
        // UParticleEmitter native default is true, independently of UseSizeScale.
        d.put("UseRegularSizeScale", tags.bool("UseRegularSizeScale", true));
        String[] floats = {"FadeInEndTime", "FadeOutStartTime", "ColorScaleRepeats", "SizeScaleRepeats",
                "RevolutionScaleRepeats", "VelocityScaleRepeats"};
        for (String name : floats) {
            d.put(name, tags.number(name, 0f));
        }
        String[] ints = {"TextureUSubdivisions", "TextureVSubdivisions", "SubdivisionStart", "SubdivisionEnd"};
        for (String name : ints) {
            d.put(name, tags.integer(name, name.startsWith("Texture") ? 1 : 0));
        }
        d.put("AddLocationFromOtherEmitter", tags.integer("AddLocationFromOtherEmitter", -1));
        String[] vectors = {"Acceleration", "StartLocationOffset", "ProjectionNormal"};
        for (String name : vectors) {
            d.put(name, tags.vector(name, new float[3]));
        }
        d.put("HasProjectionNormal", tags.has("ProjectionNormal"));
        d.put("SpinCcwOrCw", tags.vector("SpinCCWorCW", new float[] {.5f, .5f, .5f}));
        d.put("MaxAbsVelocity", tags.vector("MaxAbsVelocity", new float[] {10000f, 10000f, 10000f}));
        String[] ranges = {"StartLocationRange", "StartLocationPolarRange", "StartVelocityRange", "VelocityLossRange",
                "StartSpinRange", "SpinsPerSecondRange", "RevolutionsPerSecondRange", "RevolutionCenterOffsetRange"};
        for (String name : ranges) {
            d.put(name, tags.rangeVector(name, 0f));
        }
        d.put("StartSizeRange", tags.rangeVector("StartSizeRange", 1f));
        d.put("ColorMultiplierRange", tags.rangeVector("ColorMultiplierRange", 1f));
        range(d, tags, "LifetimeRange", "HasLifetimeRange", "LifetimeMin", "LifetimeMax");
        range(d, tags, "InitialDelayRange", "HasInitialDelayRange", "InitialDelayMin", "InitialDelayMax");
        range(d, tags, "SphereRadiusRange", "HasSphereRadiusRange", "SphereRadiusMin", "SphereRadiusMax");
        float pps = tags.number("InitialParticlesPerSecond", 0f);
        d.put("HasInitialParticlesPerSecond", tags.has("InitialParticlesPerSecond"));
        d.put("InitialParticlesPerSecond", Math.max(0, Math.round(pps)));
        d.put("RelativeWarmupTime", tags.number("RelativeWarmupTime", 0f));
        d.put("HasRelativeWarmupTime", tags.has("RelativeWarmupTime"));
        d.put("WarmupTicksPerSecond", tags.number("WarmupTicksPerSecond", 0f));
        d.put("HasWarmupTicksPerSecond", tags.has("WarmupTicksPerSecond"));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ref", export.index + 1);
        result.put("name", map.nameText(export.objectName));
        result.put("automaticInitialSpawning", tags.bool("AutomaticInitialSpawning", true));
        Tag disabled = tags.get("Disabled");
        result.put("disabled", tags.bool("Disabled", false));
        result.put("disabledSerialized", disabled != null && disabled.serialized);
        result.put("definition", d);
        result.put("colorScaleKeys", tags.colorScales());
        result.put("sizeScaleKeys", tags.sizeScales());
        result.put("unresolvedExportedDefaults", tags.unresolved);
        return result;
    }

    private static void range(Map<String, Object> d, Tags tags, String name, String present,
            String minName, String maxName) {
        Tag tag = tags.get(name);
        float[] range = tag == null ? new float[2] : tag.range();
        d.put(present, tag != null);
        d.put(minName, range[0]);
        d.put(maxName, range[1]);
        // UcEmitterDefinition has one nested range for the optional sphere radius.
        if ("SphereRadiusRange".equals(name)) {
            d.remove("SphereRadiusMin");
            d.remove("SphereRadiusMax");
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("Min", range[0]);
            value.put("Max", range[1]);
            d.put("SphereRadiusRange", value);
        }
    }

    private static boolean inside(float[] location, float[] box) {
        if (box == null) {
            return true;
        }
        for (int i = 0; i < 3; i++) {
            if (location[i] < box[i] || location[i] > box[i + 3]) {
                return false;
            }
        }
        return true;
    }

    private static UnrProperty tag(List<UnrProperty> properties, String name) {
        for (UnrProperty property : properties) {
            if (name.equals(property.name)) {
                return property;
            }
        }
        return null;
    }

    private static float number(UnrProperty property, float fallback) {
        return property == null || property.numericValue == null ? fallback : property.numericValue.floatValue();
    }

    private static boolean bool(UnrProperty property, boolean fallback) {
        return property == null || property.boolValue == null ? fallback : property.boolValue;
    }

    private static float[] vector(UnrProperty property, float[] fallback) {
        if (property == null) {
            return fallback;
        }
        float[] result = new float[3];
        for (int i = 0; i < 3; i++) {
            result[i] = Float.intBitsToFloat(i32(property.raw, property.dataAt - property.start + i * 4));
        }
        return result;
    }

    private static int[] rotator(UnrProperty property) {
        int[] result = new int[3];
        if (property != null) {
            for (int i = 0; i < 3; i++) {
                result[i] = i32(property.raw, property.dataAt - property.start + i * 4);
            }
        }
        return result;
    }

    private static int i32(byte[] data, int at) {
        return (data[at] & 0xff) | ((data[at + 1] & 0xff) << 8)
                | ((data[at + 2] & 0xff) << 16) | ((data[at + 3] & 0xff) << 24);
    }

    private static final class Tag {
        final MapPackage owner;
        final UnrProperty property;
        final boolean serialized;

        Tag(MapPackage owner, UnrProperty property, boolean serialized) {
            this.owner = owner;
            this.property = property;
            this.serialized = serialized;
        }

        List<UnrProperty> children() {
            MapExport slice = new MapExport();
            slice.body = Arrays.copyOfRange(property.raw, property.dataAt - property.start,
                    property.end - property.start);
            return UnrPropertyReader.read(owner, slice).properties;
        }

        float[] vector() {
            return Effects.vector(property, new float[3]);
        }

        float[] range() {
            float[] result = new float[2];
            for (UnrProperty child : children()) {
                if ("Min".equals(child.name)) {
                    result[0] = number(child, 0f);
                } else if ("Max".equals(child.name)) {
                    result[1] = number(child, 0f);
                }
            }
            return result;
        }
    }

    private static final class Tags {
        final Map<String, List<Tag>> values = new LinkedHashMap<>();
        final List<String> unresolved = new ArrayList<>();

        Tags(MapPackage map, List<UnrProperty> serialized, UnrDefaultsRegistry.ObjectResolution resolution) {
            for (UnrDefaultsRegistry.PropertyResolution property : resolution.properties) {
                List<Tag> tags = new ArrayList<>();
                if ("SERIALIZED_MAP".equals(property.status)) {
                    for (int ordinal : property.serializedOrdinals) {
                        for (UnrProperty candidate : serialized) {
                            if (candidate.ordinal == ordinal) {
                                tags.add(new Tag(map, candidate, true));
                            }
                        }
                    }
                } else {
                    for (UnrDefaultsRegistry.DefaultTag tag : UnrDefaultsRegistry.defaultTags(property)) {
                        tags.add(new Tag(tag.sourcePackage, tag.property, false));
                    }
                    if (tags.isEmpty() && "UNRESOLVED_NATIVE_DEFAULT".equals(property.status)) {
                        unresolved.add(property.name);
                    }
                }
                values.put(property.name.toLowerCase(Locale.ROOT), tags);
            }
        }

        Tag get(String name) {
            List<Tag> tags = values.get(name.toLowerCase(Locale.ROOT));
            return tags == null || tags.isEmpty() ? null : tags.get(0);
        }

        boolean has(String name) {
            return get(name) != null;
        }

        String text(String name, String fallback) {
            Tag tag = get(name);
            if (tag == null) {
                return fallback;
            }
            if (tag.property.objectRef != null) {
                return UnrPropertyReader.referenceText(tag.owner, tag.property.objectRef);
            }
            return tag.property.value == null ? fallback : tag.property.value;
        }

        float number(String name, float fallback) {
            Tag tag = get(name);
            return tag == null ? fallback : Effects.number(tag.property, fallback);
        }

        int integer(String name, int fallback) {
            return Math.round(number(name, fallback));
        }

        boolean bool(String name, boolean fallback) {
            Tag tag = get(name);
            return tag == null || tag.property.boolValue == null ? fallback : tag.property.boolValue;
        }

        String enumeration(String name, String[] names, String fallback) {
            Tag tag = get(name);
            if (tag == null || tag.property.numericValue == null) {
                return fallback;
            }
            int index = tag.property.numericValue.intValue();
            return index >= 0 && index < names.length ? names[index] : fallback;
        }

        Map<String, Object> vector(String name, float[] fallback) {
            Tag tag = get(name);
            float[] value = tag == null ? fallback : tag.vector();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("x", value[0]);
            result.put("y", value[1]);
            result.put("z", value[2]);
            return result;
        }

        Map<String, Object> rangeVector(String name, float fallback) {
            Map<String, Object> result = new LinkedHashMap<>();
            Tag tag = get(name);
            if (tag == null) {
                for (String axis : new String[] {"X", "Y", "Z"}) {
                    result.put(axis, range(fallback, fallback));
                }
                return result;
            }
            for (UnrProperty axis : tag.children()) {
                if (!"X".equals(axis.name) && !"Y".equals(axis.name) && !"Z".equals(axis.name)) {
                    continue;
                }
                Tag child = new Tag(tag.owner, axis, tag.serialized);
                float[] value = child.range();
                result.put(axis.name, range(value[0], value[1]));
            }
            for (String axis : new String[] {"X", "Y", "Z"}) {
                result.putIfAbsent(axis, range(fallback, fallback));
            }
            return result;
        }

        List<Map<String, Object>> weatherRangeTime() {
            List<Map<String, Object>> result = new ArrayList<>();
            Tag tag = get("WeatherRangeTime");
            if (tag == null) {
                return result;
            }
            for (UnrObjectProperties element : tag.property.arrayElements) {
                UnrProperty min = tag(element.properties, "Min");
                UnrProperty max = tag(element.properties, "Max");
                if (min != null && min.numericValue != null && max != null && max.numericValue != null) {
                    result.add(range(min.numericValue.floatValue(), max.numericValue.floatValue()));
                }
            }
            return result;
        }

        List<Map<String, Object>> colorScales() {
            List<Map<String, Object>> result = new ArrayList<>();
            Tag tag = get("ColorScale");
            if (tag == null) {
                return result;
            }
            for (UnrObjectProperties element : tag.property.arrayElements) {
                Map<String, Object> key = new LinkedHashMap<>();
                key.put("Index", result.size());
                key.put("RelativeTime", Effects.number(tag(element.properties, "RelativeTime"), 0f));
                UnrProperty color = tag(element.properties, "Color");
                int b = 255, g = 255, r = 255, a = 255;
                if (color != null) {
                    int at = color.dataAt - color.start;
                    b = color.raw[at] & 0xff;
                    g = color.raw[at + 1] & 0xff;
                    r = color.raw[at + 2] & 0xff;
                    a = color.raw[at + 3] & 0xff;
                }
                Map<String, Object> rgba = new LinkedHashMap<>();
                rgba.put("r", r / 255f);
                rgba.put("g", g / 255f);
                rgba.put("b", b / 255f);
                rgba.put("a", a / 255f);
                key.put("Color", rgba);
                result.add(key);
            }
            return result;
        }

        List<Map<String, Object>> sizeScales() {
            List<Map<String, Object>> result = new ArrayList<>();
            Tag tag = get("SizeScale");
            if (tag == null) {
                return result;
            }
            for (UnrObjectProperties element : tag.property.arrayElements) {
                Map<String, Object> key = new LinkedHashMap<>();
                key.put("Index", result.size());
                key.put("RelativeTime", Effects.number(tag(element.properties, "RelativeTime"), 0f));
                key.put("RelativeSize", Effects.number(tag(element.properties, "RelativeSize"), 1f));
                result.add(key);
            }
            return result;
        }

        static Map<String, Object> range(float min, float max) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("Min", min);
            result.put("Max", max);
            return result;
        }
    }
}
