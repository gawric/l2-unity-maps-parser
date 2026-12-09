package savemap.square;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import savemap.HouseInspect;
import savemap.MapExport;
import savemap.MapPackage;
import savemap.PackageCrypt;
import savemap.PackageReader;
import savemap.unr.UnrJson;
import savemap.unr.UnrPropertyReader;
import savemap.unr.UnrStaticMeshInstance;
import savemap.unr.UnrStaticMeshInstanceReader;
import savemap.unr.UnrTextureAnimations;
import savemap.unr.UnrZones;

/**
 * StaticMeshActors inside the command box. Coordinates remain Unreal values.
 * Version 2 also exports the exact local-light records and their High Elf FPlanes,
 * so Unity can rebuild the runtime base colors instead of treating baked zeros as final.
 */
public final class StaticMeshes implements Part {
    /** Runs only this part, preserving the other already generated square files. */
    public static void main(String[] args) throws Exception {
        if (args.length != 2 && args.length != 8) {
            throw new IllegalArgumentException(
                    "usage: StaticMeshes <map.unr> <outDir> [minX minY minZ maxX maxY maxZ]");
        }
        java.nio.file.Path map = java.nio.file.Path.of(args[0]);
        java.nio.file.Path out = java.nio.file.Path.of(args[1]);
        float[] box = null;
        if (args.length == 8) {
            box = new float[6];
            for (int i = 0; i < 6; i++) {
                box[i] = Float.parseFloat(args[i + 2]);
            }
        }
        Files.createDirectories(out);
        new StaticMeshes().write(Job.create(map, out, box, null, null, null));
    }

    @Override
    public Manifest write(Job job) throws Exception {
        float minX = job.box == null ? -Float.MAX_VALUE : job.box[0];
        float minY = job.box == null ? -Float.MAX_VALUE : job.box[1];
        float minZ = job.box == null ? -Float.MAX_VALUE : job.box[2];
        float maxX = job.box == null ? Float.MAX_VALUE : job.box[3];
        float maxY = job.box == null ? Float.MAX_VALUE : job.box[4];
        float maxZ = job.box == null ? Float.MAX_VALUE : job.box[5];
        byte[] source = Files.readAllBytes(job.map);
        PackageCrypt crypt = PackageCrypt.open(source, job.map.getFileName().toString());
        MapPackage map = PackageReader.read(crypt.decode(source), job.map.getFileName().toString());
        UnrZones zones = new UnrZones(map);
        Map<Integer, SquareLight> lights = SquareLights.byRef(map);
        Set<Integer> usedLights = new LinkedHashSet<>();
        List<Map<String, Object>> actors = new ArrayList<>();
        StringBuilder lines = new StringBuilder();
        TreeSet<String> meshNames = new TreeSet<>();
        int localRecords = 0;
        UnrTextureAnimations textureAnimations = new UnrTextureAnimations(job.clientRoot);
        Map<Integer, List<Map<String, Object>>> animationsByMesh = new HashMap<>();

        for (MapExport export : map.exports) {
            String actorClass = HouseInspect.shortClass(export);
            // Movable actors have the same StaticMesh/transform payload as static ones.
            // Superion uses L2MovableStaticMeshActor for structural parts; older maps
            // such as 20_10 use Engine.MovableStaticMeshActor for triggered fire bowls.
            // Their optional StaticMeshInstance is handled independently below.
            if (!"StaticMeshActor".equals(actorClass)
                    && !"L2MovableStaticMeshActor".equals(actorClass)
                    && !"MovableStaticMeshActor".equals(actorClass)) {
                continue;
            }
            HouseInspect.ParsedObject parsed = HouseInspect.parseObject(map, export);
            HouseInspect.Prop location = find(parsed, "Location");
            if (location == null) {
                continue;
            }
            float x = f(export.body, location.dataAt);
            float y = f(export.body, location.dataAt + 4);
            float z = f(export.body, location.dataAt + 8);
            if (x < minX || x > maxX || y < minY || y > maxY || z < minZ || z > maxZ) {
                continue;
            }
            HouseInspect.Prop mesh = find(parsed, "StaticMesh");
            if (mesh == null) {
                continue;
            }
            String meshText = HouseInspect.refText(map, mesh.objectRef);
            meshNames.add(meshText);
            HouseInspect.Prop rotation = find(parsed, "Rotation");
            int pitch = rotation == null ? 0 : i(export.body, rotation.dataAt);
            int yaw = rotation == null ? 0 : i(export.body, rotation.dataAt + 4);
            int roll = rotation == null ? 0 : i(export.body, rotation.dataAt + 8);
            float scale = number(parsed, export.body, "DrawScale", 1.0f);
            float[] scale3d = vector(parsed, export.body, "DrawScale3D", 1.0f);
            ActorLight light = actorLight(parsed, export.body);

            Map<String, Object> actor = new LinkedHashMap<>();
            actor.put("ref", export.index + 1);
            actor.put("name", map.nameText(export.objectName));
            String group = "";
            List<Integer> zoneStates = new ArrayList<>();
            for (savemap.unr.UnrProperty property : UnrPropertyReader.read(map, export).properties) {
                if ("Group".equals(property.name)) {
                    group = property.value == null ? "" : property.value;
                } else if ("ZoneRenderState".equals(property.name)) {
                    for (savemap.unr.UnrObjectProperties element : property.arrayElements) {
                        int zoneState = 0;
                        for (savemap.unr.UnrProperty nested : element.properties) {
                            if ("ZoneState".equals(nested.name) && nested.numericValue != null) {
                                zoneState = nested.numericValue.intValue();
                            }
                        }
                        zoneStates.add(zoneState);
                    }
                }
            }
            int[] zoneRenderStates = new int[zoneStates.size()];
            for (int i = 0; i < zoneStates.size(); i++) {
                zoneRenderStates[i] = zoneStates.get(i);
            }
            actor.put("group", group);
            actor.put("zoneRenderStates", zoneRenderStates);
            actor.put("package", packageOf(meshText));
            actor.put("mesh", shortMesh(meshText));
            actor.put("sourceMesh", fullMesh(meshText));
            actor.put("assetMesh", shortMesh(meshText));
            actor.put("textureAnimations", animationsByMesh.computeIfAbsent(mesh.objectRef,
                    ref -> textureAnimations.forStaticMesh(map, ref)));
            actor.put("location", new float[] { x, y, z });
            actor.put("rotation", new int[] { pitch, yaw, roll });
            actor.put("drawScale", scale);
            actor.put("scale3d", scale3d);
            Map<String, Object> movement = movableMovement(parsed, export.body, actorClass,
                    export.index + 1, new float[] { x, y, z }, new int[] { pitch, yaw, roll },
                    scale, scale3d);
            if (movement != null) {
                actor.put("movement", movement);
            }
            Map<String, Object> legacyMovement = legacyMovableMovement(
                    map, parsed, export.body, actorClass, export.index + 1, new int[] { pitch, yaw, roll });
            if (legacyMovement != null) {
                actor.put("legacyMovement", legacyMovement);
            }
            actor.put("renderKind", isTree(packageOf(meshText), shortMesh(meshText)) ? "tree" : "staticMesh");
            actor.put("sunAffect", light.sunAffect);
            actor.put("sunAffectSerialized", light.sunAffectSerialized);
            actor.put("sunAffectSource", light.sunAffectSerialized
                    ? "SERIALIZED_MAP" : "UNRESOLVED_NATIVE_DEFAULT");
            actor.put("ambientGlow", light.ambientGlow);
            UnrZones.Zone zone = zones.forActor(parsed, export.body);
            if (zone != null) {
                actor.put("zoneRef", zone.ref);
                int[] selfAmbient = zones.selfAmbientColor(zone, parsed, export.body);
                if (selfAmbient != null) {
                    actor.put("selfAmbientColor", selfAmbient);
                    actor.put("selfAmbientSource", zone.ambientVectorSource + "+AmbientGlow");
                }
            }
            actor.put("lightIntensity", number(parsed, export.body, "LightIntensity", 1.0f));
            actor.put("ambientIntensity", number(parsed, export.body, "AmbientIntensity", 1.0f));

            List<Map<String, Object>> local = new ArrayList<>();
            int[] colors = new int[0];
            HouseInspect.Prop instanceProp = find(parsed, "StaticMeshInstance");
            if (instanceProp != null && instanceProp.objectRef > 0 && instanceProp.objectRef <= map.exports.size()) {
                MapExport instance = map.exports.get(instanceProp.objectRef - 1);
                actor.put("instanceRef", instanceProp.objectRef);
                UnrStaticMeshInstance nativeInstance = UnrStaticMeshInstanceReader.read(
                        map, instance, UnrPropertyReader.read(map, instance));
                actor.put("instanceExactFit", nativeInstance.complete && nativeInstance.unknownRanges().isEmpty());
                if (!nativeInstance.complete) {
                    actor.put("instanceError", nativeInstance.error);
                }
                colors = colors(nativeInstance.colors);
                for (UnrStaticMeshInstance.LightRecord record : nativeInstance.lightRecordsA.records) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("lightRef", record.objectRef);
                    SquareLight sourceLight = lights.get(record.objectRef);
                    row.put("light", sourceLight == null ? null : sourceLight.name);
                    row.put("mask", unsigned(record.mask));
                    row.put("tailValue", record.tailValue);
                    local.add(row);
                    localRecords++;
                    if (sourceLight != null) {
                        usedLights.add(record.objectRef);
                    }
                }
            }
            actor.put("vertexColors", colors);
            actor.put("bakedColorOrder", "BGRA");
            actor.put("localLights", local);
            actors.add(actor);

            lines.append(String.format(
                    Locale.US,
                    "%s %.3f %.3f %.3f %d %d %d %.4f %.4f %.4f %.4f sunAffect=%d sunKnown=%d ambientGlow=%d colors=%d localLights=%d%n",
                    shortMesh(meshText), x, y, z, pitch, yaw, roll, scale,
                    scale3d[0], scale3d[1], scale3d[2], light.sunAffect ? 1 : 0,
                    light.sunAffectSerialized ? 1 : 0, light.ambientGlow, colors.length / 4, local.size()));
        }

        // Interlude has no server-driven High Elf Shuttle. Keep the Cruma cabin
        // statically at its lower stop; do not fill or otherwise alter the BSP shaft.
        addInterludeCrumaElevator(job, actors, meshNames);

        java.nio.file.Path assetClient = job.clientRoot != null
                ? job.clientRoot
                : job.systemDir == null ? null : job.systemDir.getParent();
        StaticMeshAliases.annotateActors(actors, assetClient, job.out);

        List<Map<String, Object>> lightRows = new ArrayList<>();
        for (Integer ref : usedLights) {
            lightRows.add(lights.get(ref).map());
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("kind", "staticMeshes");
        root.put("format", 2);
        root.put("colorStreamSemantics", "Serialized BGRA is baked input, not the final runtime local-light color");
        root.put("localLightFormula", "CalculateStaticMeshLighting 0x209648D0; SampleIntensity 0x2095B030");
        root.put("lightColorFormula", "UnrealHsv(hue,saturation,255)*LightBrightness/255; W=LightBrightness/255");
        root.put("maskBitOrder", "LSB-first");
        root.put("actors", actors);
        root.put("lights", lightRows);

        Files.writeString(job.out.resolve("actors.txt"), lines.toString());
        Files.writeString(job.out.resolve("meshes.txt"),
                String.join("\n", meshNames) + (meshNames.isEmpty() ? "" : "\n"));
        UnrJson.write(job.out.resolve("static-meshes.json"), root);
        textureAnimations.printWarnings();
        System.out.printf(Locale.US, "actors=%d localLights=%d lights=%d %s file=%s%n",
                actors.size(), localRecords, lightRows.size(), textureAnimations.summary(),
                job.out.resolve("static-meshes.json"));
        return new Manifest("staticMeshes", "static-meshes.json");
    }

    private static void addInterludeCrumaElevator(
            Job job, List<Map<String, Object>> actors, Set<String> meshNames) {
        String mapName = job.map.getFileName().toString();
        if (!"20_21.unr".equalsIgnoreCase(mapName)
                && !"20_21_Classic.unr".equalsIgnoreCase(mapName)) {
            return;
        }
        actors.add(crumaElevatorActor(
                "CrumaElevatorStatic", "Cruma_Elevator", "staticMeshNoCollision"));
        actors.add(crumaElevatorActor(
                "CrumaElevatorCollisionStatic", "Cruma_Elevator_C", "collisionOnly"));
        meshNames.add("StaticMesh'Dion_Cruma_Tower_S.Cruma_Elevator");
        meshNames.add("StaticMesh'Dion_Cruma_Tower_S.Cruma_Elevator_C");
    }

    private static Map<String, Object> crumaElevatorActor(
            String name, String mesh, String renderKind) {
        Map<String, Object> actor = new LinkedHashMap<>();
        actor.put("ref", -1);
        actor.put("name", name);
        actor.put("package", "Dion_Cruma_Tower_S");
        actor.put("mesh", mesh);
        actor.put("sourceMesh", "Dion_Cruma_Tower_S." + mesh);
        actor.put("assetMesh", mesh);
        // UModel's FBX exporter flips V; this synthetic actor has no USX vertex record.
        actor.put("textureVSign", -1.0f);
        actor.put("textureAnimations", new ArrayList<>());
        actor.put("location", new float[] {17728.0f, 114176.0f, -11712.0f});
        actor.put("rotation", new int[] {0, 0, 0});
        actor.put("drawScale", 1.0f);
        actor.put("scale3d", new float[] {1.0f, 1.0f, 1.0f});
        actor.put("renderKind", renderKind);
        actor.put("sunAffect", false);
        actor.put("sunAffectSerialized", true);
        actor.put("sunAffectSource", "INTERLUDE_STATIC_SHUTTLE");
        actor.put("ambientGlow", -1);
        actor.put("zoneRef", 44);
        actor.put("selfAmbientColor", new int[] {57, 57, 57});
        actor.put("selfAmbientSource", "Cruma lower stop ZoneInfo");
        actor.put("lightIntensity", 1.0f);
        actor.put("ambientIntensity", 1.0f);
        actor.put("vertexColors", new int[0]);
        actor.put("localLights", new ArrayList<>());
        return actor;
    }

    private static int[] colors(UnrStaticMeshInstance.ColorStream stream) {
        int[] result = new int[stream.values.size() * 4];
        for (int i = 0; i < stream.values.size(); i++) {
            UnrStaticMeshInstance.Color color = stream.values.get(i);
            result[i * 4] = color.b;
            result[i * 4 + 1] = color.g;
            result[i * 4 + 2] = color.r;
            result[i * 4 + 3] = color.a;
        }
        return result;
    }

    private static int[] unsigned(byte[] bytes) {
        int[] result = new int[bytes.length];
        for (int i = 0; i < bytes.length; i++) {
            result[i] = bytes[i] & 0xFF;
        }
        return result;
    }

    private static HouseInspect.Prop find(HouseInspect.ParsedObject parsed, String name) {
        for (HouseInspect.Prop prop : parsed.properties) {
            if (name.equals(prop.name)) {
                return prop;
            }
        }
        return null;
    }

    private static String packageOf(String text) {
        int colon = text.lastIndexOf(':');
        if (colon >= 0) {
            text = text.substring(colon + 1);
        }
        int dot = text.indexOf('.');
        return dot >= 0 ? text.substring(0, dot) : "";
    }

    private static String fullMesh(String text) {
        int colon = text.lastIndexOf(':');
        return colon >= 0 ? text.substring(colon + 1) : text;
    }

    private static String shortMesh(String text) {
        String full = fullMesh(text);
        int dot = full.lastIndexOf('.');
        return dot >= 0 ? full.substring(dot + 1) : full;
    }

    private static boolean isTree(String packageName, String meshName) {
        String packageLower = packageName.toLowerCase(Locale.ROOT);
        String meshLower = meshName.toLowerCase(Locale.ROOT);
        return packageLower.contains("tree")
                || meshLower.startsWith("tree")
                || meshLower.contains("_tree");
    }

    private static ActorLight actorLight(HouseInspect.ParsedObject parsed, byte[] body) {
        ActorLight light = new ActorLight();
        for (HouseInspect.Prop prop : parsed.properties) {
            if ("bSunAffect".equals(prop.name)) {
                light.sunAffect = prop.array;
                light.sunAffectSerialized = true;
            } else if ("AmbientGlow".equals(prop.name) && prop.type == 1
                    && body != null && prop.dataAt >= 0 && prop.dataAt < body.length) {
                light.ambientGlow = body[prop.dataAt] & 0xFF;
            }
        }
        return light;
    }

    private static float number(HouseInspect.ParsedObject parsed, byte[] body, String name, float fallback) {
        HouseInspect.Prop prop = find(parsed, name);
        if (prop == null || prop.dataAt < 0) {
            return fallback;
        }
        if (prop.type == 1 && prop.dataAt < body.length) {
            return body[prop.dataAt] & 0xFF;
        }
        if ((prop.type == 2 || prop.type == 4) && prop.dataAt + 4 <= body.length) {
            int value = i(body, prop.dataAt);
            return prop.type == 4 ? Float.intBitsToFloat(value) : value;
        }
        return fallback;
    }

    private static float[] vector(HouseInspect.ParsedObject parsed, byte[] body, String name, float fallback) {
        HouseInspect.Prop prop = find(parsed, name);
        if (prop == null || prop.dataAt < 0 || prop.dataAt + 12 > body.length) {
            return new float[] { fallback, fallback, fallback };
        }
        return new float[] {
                f(body, prop.dataAt), f(body, prop.dataAt + 4), f(body, prop.dataAt + 8)
        };
    }

    private static Map<String, Object> legacyMovableMovement(
            MapPackage map, HouseInspect.ParsedObject parsed, byte[] body, String actorClass,
            int sourceRef, int[] rotation) {
        if (!"MovableStaticMeshActor".equals(actorClass)) {
            return null;
        }
        int physics = (int) number(parsed, body, "Physics", 20.0f);
        if (physics != 20) {
            return null;
        }
        boolean initialized = bool(parsed, "bL2InitMove", false);
        Map<String, Object> movement = new LinkedHashMap<>();
        movement.put("seed", sourceRef);
        movement.put("physics", physics);
        movement.put("initialized", initialized);
        movement.put("randomStart", bool(parsed, "bUseL2RotatorRandomStart", true));
        movement.put("randomMax", bool(parsed, "bUseL2RotatorMaxRandom", false));
        movement.put("originRotation", initialized ? rotator(parsed, body, "L2OrgRotator") : rotation.clone());
        movement.put("rotation", rotation.clone());
        movement.put("cycleDeltaTime", l2RotatorTime(map, parsed, body, "L2CycleDeltaTime"));
        movement.put("currentCycleTime", l2RotatorTime(map, parsed, body, "L2CurrentCycleTime"));
        movement.put("currentMax", l2RotatorTime(map, parsed, body, "L2CurrentMax"));
        movement.put("accelRatio", l2RotatorTime(map, parsed, body, "L2AccelRatio"));
        movement.put("rotationRate", rotator(parsed, body, "L2RotatorRate"));
        movement.put("rotationMax", rotator(parsed, body, "L2RotatorMax"));
        return movement;
    }

    private static float[] l2RotatorTime(
            MapPackage map, HouseInspect.ParsedObject parsed, byte[] body, String propertyName) {
        float[] result = new float[3];
        HouseInspect.Prop prop = find(parsed, propertyName);
        if (prop == null) {
            return result;
        }
        if (prop.dataAt < 0 || prop.size < 0 || prop.dataAt + prop.size > body.length) {
            throw new IllegalArgumentException(propertyName + ": invalid L2RotatorTime bounds");
        }

        int end = prop.dataAt + prop.size;
        int[] cursor = { prop.dataAt };
        for (int field = 0; field < 3; field++) {
            if (cursor[0] + 6 > end) {
                throw new IllegalArgumentException(propertyName + ": truncated L2RotatorTime field " + field);
            }
            int nameIndex = compactIndex(body, cursor, end);
            int info = body[cursor[0]++] & 0xFF;
            if (info != 0x24) {
                throw new IllegalArgumentException(propertyName + ": expected FloatProperty, info=" + info);
            }
            String fieldName = map.nameText(nameIndex);
            int axis;
            if ("PitchTime".equals(fieldName)) {
                axis = 0;
            } else if ("YawTime".equals(fieldName)) {
                axis = 1;
            } else if ("RollTime".equals(fieldName)) {
                axis = 2;
            } else {
                throw new IllegalArgumentException(propertyName + ": unknown L2RotatorTime field " + fieldName);
            }
            if (cursor[0] + 4 > end) {
                throw new IllegalArgumentException(propertyName + ": truncated L2RotatorTime value " + fieldName);
            }
            result[axis] = f(body, cursor[0]);
            cursor[0] += 4;
        }
        if (cursor[0] >= end || body[cursor[0]] != 0) {
            throw new IllegalArgumentException(propertyName + ": missing L2RotatorTime terminator");
        }
        return result;
    }

    private static int compactIndex(byte[] body, int[] cursor, int end) {
        int result = 0;
        boolean signed = false;
        for (int i = 0; i < 5; i++) {
            if (cursor[0] >= end) {
                throw new IllegalArgumentException("Truncated compact name index");
            }
            int value = body[cursor[0]++] & 0xFF;
            if (i == 0) {
                signed = (value & 0x80) != 0;
                result = value & 0x3F;
                if ((value & 0x40) == 0) {
                    break;
                }
            } else if (i == 4) {
                result |= (value & 0x1F) << 27;
            } else {
                result |= (value & 0x7F) << (6 + (i - 1) * 7);
                if ((value & 0x80) == 0) {
                    break;
                }
            }
        }
        return signed ? -result : result;
    }

    private static Map<String, Object> movableMovement(
            HouseInspect.ParsedObject parsed, byte[] body, String actorClass,
            int sourceRef, float[] location, int[] rotation,
            float drawScale, float[] scale3d) {
        if (!"L2MovableStaticMeshActor".equals(actorClass)) {
            return null;
        }
        int physics = (int) number(parsed, body, "Physics", 20.0f);
        if (physics != 20) {
            return null;
        }

        boolean initialized = bool(parsed, "bInitialized", false);
        float[] deltaLocation = vector(parsed, body, "DeltaLocation", 0.0f);
        int[] deltaRotation = rotator(parsed, body, "DeltaRotation");
        float[] deltaScale = vector(parsed, body, "DeltaScale", 0.0f);
        float[] translationCurrent = vector(parsed, body, "TranslationCurrent", 0.0f);
        float[] originLocation = vector(parsed, body, "OrgLocation", 0.0f);
        int[] originRotation = rotator(parsed, body, "OrgRotation");
        float[] originScale = vector(parsed, body, "OrgScale", 0.0f);
        if (!initialized) {
            originRotation = new int[] {
                    rotation[0] - deltaRotation[0],
                    rotation[1] - deltaRotation[1],
                    rotation[2] - deltaRotation[2]
            };
            float[] candidate = new float[] {
                    location[0] - deltaLocation[0],
                    location[1] - deltaLocation[1],
                    location[2] - deltaLocation[2]
            };
            if (!same(originLocation, candidate)) {
                candidate = location.clone();
                translationCurrent = new float[3];
            }
            originLocation = candidate;
            originScale = new float[] {
                    scale3d[0] - deltaScale[0],
                    scale3d[1] - deltaScale[1],
                    scale3d[2] - deltaScale[2]
            };
        }

        Map<String, Object> movement = new LinkedHashMap<>();
        movement.put("seed", sourceRef);
        movement.put("physics", physics);
        movement.put("initialized", initialized);
        movement.put("randomStart", bool(parsed, "bRandomStart", true));
        movement.put("randomMax", bool(parsed, "bRandomMax", false));
        movement.put("rotatedTranslation", bool(parsed, "bUseRotatedTranslation", false));
        movement.put("originLocation", originLocation);
        movement.put("originRotation", originRotation);
        movement.put("originScale", originScale);
        movement.put("location", location.clone());
        movement.put("rotation", rotation.clone());
        movement.put("scale3d", scale3d.clone());
        movement.put("drawScale", drawScale);
        movement.put("translationMax", vector(parsed, body, "TranslationMax", 0.0f));
        movement.put("translationRate", vector(parsed, body, "TranslationRate", 0.0f));
        movement.put("translationCurrent", translationCurrent);
        movement.put("translationMaxRatio", vector(parsed, body, "TranslationMaxRatio", 0.0f));
        movement.put("rotationMax", rotator(parsed, body, "RotationMax"));
        movement.put("rotationRate", rotator(parsed, body, "RotationRate"));
        movement.put("rotationCurrent", vector(parsed, body, "RotationCurrent", 0.0f));
        movement.put("rotationMaxRatio", vector(parsed, body, "RotationMaxRatio", 0.0f));
        movement.put("scaleMax", vector(parsed, body, "ScaleMax", 0.0f));
        movement.put("scaleRate", vector(parsed, body, "ScaleRate", 0.0f));
        movement.put("scaleCurrent", vector(parsed, body, "ScaleCurrent", 0.0f));
        movement.put("scaleMaxRatio", vector(parsed, body, "ScaleMaxRatio", 0.0f));
        return movement;
    }

    private static boolean bool(HouseInspect.ParsedObject parsed, String name, boolean fallback) {
        HouseInspect.Prop prop = find(parsed, name);
        return prop == null ? fallback : prop.array;
    }

    private static int[] rotator(HouseInspect.ParsedObject parsed, byte[] body, String name) {
        HouseInspect.Prop prop = find(parsed, name);
        if (prop == null || prop.dataAt < 0 || prop.dataAt + 12 > body.length) {
            return new int[3];
        }
        return new int[] {
                i(body, prop.dataAt), i(body, prop.dataAt + 4), i(body, prop.dataAt + 8)
        };
    }

    private static boolean same(float[] left, float[] right) {
        return left[0] == right[0] && left[1] == right[1] && left[2] == right[2];
    }

    private static final class ActorLight {
        boolean sunAffect;
        boolean sunAffectSerialized;
        int ambientGlow = -1;
    }

    private static float f(byte[] body, int at) {
        return Float.intBitsToFloat(i(body, at));
    }

    private static int i(byte[] body, int at) {
        return (body[at] & 0xFF)
                | ((body[at + 1] & 0xFF) << 8)
                | ((body[at + 2] & 0xFF) << 16)
                | ((body[at + 3] & 0xFF) << 24);
    }
}
