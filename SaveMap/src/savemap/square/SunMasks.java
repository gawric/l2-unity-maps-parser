package savemap.square;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import savemap.HouseInspect;
import savemap.MapExport;
import savemap.MapPackage;
import savemap.PackageCrypt;
import savemap.PackageReader;
import savemap.unr.UnrJson;
import savemap.unr.UnrObjectProperties;
import savemap.unr.UnrPropertyReader;
import savemap.unr.UnrStaticMeshInstance;
import savemap.unr.UnrStaticMeshInstanceReader;

/**
 * Exact UStaticMeshInstance.LightRecordsB sun masks and the original USX vertices.
 * LightRecordsA contains ordinary local lights and must never be used as sun slots.
 */
public final class SunMasks implements Part {
    /** Runs only the exact mask export, without regenerating the USX vertex sidecar. */
    public static void main(String[] args) throws Exception {
        if (args.length != 2 && args.length != 8) {
            throw new IllegalArgumentException(
                    "usage: SunMasks <map.unr> <outDir> [minX minY minZ maxX maxY maxZ]");
        }
        Path map = Path.of(args[0]);
        Path out = Path.of(args[1]);
        float[] box = null;
        if (args.length == 8) {
            box = new float[6];
            for (int i = 0; i < 6; i++) {
                box[i] = Float.parseFloat(args[i + 2]);
            }
        }
        Files.createDirectories(out);
        writeExactMasks(Job.create(map, out, box, null, null, null));
    }

    @Override
    public Manifest write(Job job) throws Exception {
        if (job.engineJar == null || job.systemDir == null) {
            System.out.println("sun masks skipped: pass --engine <L2Engine.jar> and --system <client/system>");
            return null;
        }
        writeExactMasks(job);
        String java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")
                        ? "java.exe" : "java").toString();
        run(java, job, "map-staticmesh-vertices", job.out.resolve("static-mesh-vertices.json"));
        return new Manifest("staticMeshSunMasks", "static-mesh-sun-masks.json", "static-mesh-vertices.json");
    }

    static void writeExactMasks(Job job) throws Exception {
        byte[] source = Files.readAllBytes(job.map);
        PackageCrypt crypt = PackageCrypt.open(source, job.map.getFileName().toString());
        MapPackage map = PackageReader.read(crypt.decode(source), job.map.getFileName().toString());
        List<Map<String, Object>> rows = new ArrayList<>();
        int actorCount = 0;
        int withMasks = 0;
        int missingInstance = 0;
        int noMasks = 0;

        for (MapExport actor : map.exports) {
            if (!"StaticMeshActor".equals(HouseInspect.shortClass(actor))) {
                continue;
            }
            actorCount++;
            HouseInspect.ParsedObject parsed = HouseInspect.parseObject(map, actor);
            HouseInspect.Prop mesh = find(parsed, "StaticMesh");
            HouseInspect.Prop instanceRef = find(parsed, "StaticMeshInstance");
            HouseInspect.Prop location = find(parsed, "Location");
            if (mesh == null || instanceRef == null || location == null || !inside(actor.body, location, job.box)) {
                continue;
            }

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("actor", map.nameText(actor.objectName));
            row.put("actorExportIndex", actor.index);
            row.put("mesh", HouseInspect.refText(map, mesh.objectRef));
            row.put("instance", HouseInspect.refText(map, instanceRef.objectRef));
            row.put("location", vector(actor.body, location));
            row.put("rotation", rotator(actor.body, find(parsed, "Rotation")));
            row.put("drawScale", Float.toString(number(actor.body, find(parsed, "DrawScale"), 1.0f)));
            row.put("drawScale3D", vector(actor.body, find(parsed, "DrawScale3D"), 1.0f));
            row.put("sunAffect", boolText(find(parsed, "bSunAffect")));
            row.put("shadowCast", boolText(find(parsed, "bShadowCast")));

            int ref = instanceRef.objectRef;
            if (ref <= 0 || ref > map.exports.size()) {
                missingInstance++;
                row.put("error", "instance export not found: " + ref);
                row.put("maskBytes", 0);
                row.put("masks", List.of());
                rows.add(row);
                continue;
            }

            MapExport instanceExport = map.exports.get(ref - 1);
            UnrObjectProperties properties = UnrPropertyReader.read(map, instanceExport);
            UnrStaticMeshInstance instance = UnrStaticMeshInstanceReader.read(map, instanceExport, properties);
            UnrStaticMeshInstance.LightArray sun = instance.lightRecordsB;
            row.put("nativeOffset", sun.start);
            if (!instance.complete) {
                noMasks++;
                row.put("error", "incomplete StaticMeshInstance: " + instance.error);
                row.put("maskBytes", 0);
                row.put("masks", List.of());
            } else if (sun.count == 0) {
                noMasks++;
                row.put("maskBytes", 0);
                row.put("masks", List.of());
            } else {
                List<String> encoded = new ArrayList<>(sun.records.size());
                List<String> hashes = new ArrayList<>(sun.records.size());
                List<Integer> setBits = new ArrayList<>(sun.records.size());
                int maskBytes = sun.records.get(0).maskCount;
                boolean compatible = sun.records.size() == 8;
                for (UnrStaticMeshInstance.LightRecord record : sun.records) {
                    compatible &= record.maskCount == maskBytes && maskBytes > 0;
                    encoded.add(Base64.getEncoder().encodeToString(record.mask));
                    hashes.add(String.format(Locale.ROOT, "%08X", fnv1a(record.mask)));
                    setBits.add(record.setBits.size());
                }
                row.put("maskBytes", maskBytes);
                row.put("masks", compatible ? encoded : List.of());
                row.put("hashes", hashes);
                row.put("setBits", setBits);
                if (compatible) {
                    withMasks++;
                } else {
                    noMasks++;
                    row.put("error", "LightRecordsB must contain eight equal non-empty masks");
                }
            }
            rows.add(row);
        }

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("ok", true);
        root.put("command", "map-staticmesh-masks");
        root.put("maskSource", "UStaticMeshInstance.LightRecordsB_SunSlots");
        root.put("maskBitOrder", "LSB-first");
        root.put("package", job.id());
        root.put("actorCount", actorCount);
        root.put("rowCount", rows.size());
        root.put("withMasks", withMasks);
        root.put("missingInstance", missingInstance);
        root.put("noMasks", noMasks);
        root.put("actors", rows);
        Path out = job.out.resolve("static-mesh-sun-masks.json");
        UnrJson.write(out, root);
        System.out.printf(Locale.ROOT,
                "map-staticmesh-masks exact LightRecordsB actors=%d rows=%d withMasks=%d noMasks=%d file=%s%n",
                actorCount, rows.size(), withMasks, noMasks, out);
    }

    private static void run(String java, Job job, String command, Path out) throws Exception {
        List<String> args = new ArrayList<>();
        args.add(java);
        args.add("-jar");
        args.add(job.engineJar.toString());
        args.add(command);
        args.add("--in");
        args.add(job.map.toString());
        args.add("--out");
        args.add(out.toString());
        args.add("--system");
        args.add(job.systemDir.toString());
        ProcessBuilder process = new ProcessBuilder(args);
        process.inheritIO();
        int code = process.start().waitFor();
        if (code != 0) {
            throw new IllegalStateException(command + " exit " + code);
        }
        System.out.println(command + " file=" + out);
    }

    private static HouseInspect.Prop find(HouseInspect.ParsedObject parsed, String name) {
        for (HouseInspect.Prop property : parsed.properties) {
            if (name.equals(property.name)) {
                return property;
            }
        }
        return null;
    }

    private static boolean inside(byte[] body, HouseInspect.Prop location, float[] box) {
        if (box == null) {
            return true;
        }
        float x = floatAt(body, location.dataAt);
        float y = floatAt(body, location.dataAt + 4);
        float z = floatAt(body, location.dataAt + 8);
        return x >= box[0] && x <= box[3] && y >= box[1] && y <= box[4] && z >= box[2] && z <= box[5];
    }

    private static String boolText(HouseInspect.Prop property) {
        return property != null && property.array ? "True" : "False";
    }

    private static String vector(byte[] body, HouseInspect.Prop property) {
        return vector(body, property, 0.0f);
    }

    private static String vector(byte[] body, HouseInspect.Prop property, float fallback) {
        if (property == null || property.dataAt < 0 || property.dataAt + 12 > body.length) {
            return String.format(Locale.ROOT, "(X=%s,Y=%s,Z=%s)", fallback, fallback, fallback);
        }
        return String.format(Locale.ROOT, "(X=%s,Y=%s,Z=%s)",
                floatAt(body, property.dataAt), floatAt(body, property.dataAt + 4), floatAt(body, property.dataAt + 8));
    }

    private static String rotator(byte[] body, HouseInspect.Prop property) {
        if (property == null || property.dataAt < 0 || property.dataAt + 12 > body.length) {
            return "(Pitch=0,Yaw=0,Roll=0)";
        }
        return String.format(Locale.ROOT, "(Pitch=%d,Yaw=%d,Roll=%d)",
                intAt(body, property.dataAt), intAt(body, property.dataAt + 4), intAt(body, property.dataAt + 8));
    }

    private static float number(byte[] body, HouseInspect.Prop property, float fallback) {
        if (property == null || property.dataAt < 0 || property.dataAt + 4 > body.length) {
            return fallback;
        }
        return property.type == 2 ? intAt(body, property.dataAt) : floatAt(body, property.dataAt);
    }

    private static float floatAt(byte[] body, int at) {
        return Float.intBitsToFloat(intAt(body, at));
    }

    private static int intAt(byte[] body, int at) {
        return (body[at] & 255) | ((body[at + 1] & 255) << 8)
                | ((body[at + 2] & 255) << 16) | ((body[at + 3] & 255) << 24);
    }

    private static int fnv1a(byte[] data) {
        int hash = 0x811c9dc5;
        for (byte value : data) {
            hash ^= value & 255;
            hash *= 0x01000193;
        }
        return hash;
    }
}
