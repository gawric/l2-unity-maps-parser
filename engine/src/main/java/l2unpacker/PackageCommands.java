package l2unpacker;

import acmi.l2.clientmod.crypt.L2Crypt;
import acmi.l2.clientmod.io.RandomAccess;
import acmi.l2.clientmod.io.UnrealPackage;
import acmi.l2.clientmod.unreal.Environment;
import acmi.l2.clientmod.unreal.UnrealSerializerFactory;
import acmi.l2.clientmod.unreal.engine.StaticMesh;
import acmi.l2.clientmod.unreal.engine.Texture;
import acmi.l2.clientmod.unreal.properties.L2Property;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class PackageCommands {
    private PackageCommands() {
    }

    static String info() {
        return Json.object(
                "ok", true,
                "command", "info",
                "engine", "L2Engine",
                "version", "0.1.0",
                "java", System.getProperty("java.version"),
                "vendor", System.getProperty("java.vendor"),
                "l2io", "com.github.acmi:l2io:2.2.6",
                "l2unreal", "com.github.acmi:L2unreal:1.5.6"
        );
    }

    static String decrypt(File in, File out) throws Exception {
        if (out.getParentFile() != null) {
            Files.createDirectories(out.getParentFile().toPath());
        }
        String header = peekCryptHeader(in);
        try (InputStream input = isEncryptedHeader(header) ? L2Crypt.getInputStream(in) : new FileInputStream(in);
             OutputStream output = Files.newOutputStream(out.toPath())) {
            input.transferTo(output);
        }
        return Json.object(
                "ok", true,
                "command", "decrypt",
                "in", in.getAbsolutePath(),
                "out", out.getAbsolutePath(),
                "header", header,
                "size", out.length()
        );
    }

    private static String peekCryptHeader(File file) throws Exception {
        byte[] header = new byte[Math.min(28, (int) file.length())];
        try (InputStream in = new FileInputStream(file)) {
            int read = in.read(header);
            if (read < 28) {
                return "";
            }
        }
        return new String(header, java.nio.charset.StandardCharsets.UTF_16LE);
    }

    private static boolean isEncryptedHeader(String header) {
        return header != null && header.matches("Lineage2Ver\\d{3}");
    }

    static String inspect(File file) {
        try (UnrealPackage up = new UnrealPackage(file, true)) {
            Progress.report("reading exports", 0, up.getExportTable().size());
            List<String> exports = new ArrayList<>(up.getExportTable().size());
            int i = 0;
            for (UnrealPackage.ExportEntry entry : up.getExportTable()) {
                exports.add(Json.object(
                        "index", entry.getIndex(),
                        "name", entry.getObjectInnerFullName(),
                        "fullName", entry.getObjectFullName(),
                        "className", safeClass(entry),
                        "superClass", safeSuper(entry),
                        "size", entry.getSize(),
                        "offset", entry.getOffset(),
                        "flags", entry.getObjectFlags()
                ));
                i++;
                if (i % 5000 == 0) {
                    Progress.report("reading exports", i, up.getExportTable().size());
                }
            }

            List<String> imports = new ArrayList<>(up.getImportTable().size());
            for (UnrealPackage.ImportEntry entry : up.getImportTable()) {
                imports.add(Json.object(
                        "index", entry.getIndex(),
                        "name", entry.getObjectInnerFullName(),
                        "className", entry.getFullClassName()
                ));
            }

            return Json.object(
                    "ok", true,
                    "command", "inspect",
                    "package", packageInfo(file, up),
                    "exports", exports,
                    "imports", imports
            );
        }
    }

    static String export(File file, File outDir, String entryName, File systemDir) throws Exception {
        Files.createDirectories(outDir.toPath());
        try (UnrealPackage up = new UnrealPackage(file, true)) {
            List<UnrealPackage.ExportEntry> selected = select(up, entryName);
            writeIndexes(outDir.toPath(), file, up);
            List<UnrealPackage.ExportEntry> scripts = selected.stream().filter(PackageCommands::isScriptText).toList();
            int written;
            String mode;
            if (!scripts.isEmpty()) {
                mode = "ucc-classes";
                written = writeScriptClasses(outDir.toPath(), up, scripts);
            } else {
                mode = "objects";
                UnrealSerializerFactory factory = tryCreateFactory(systemDir);
                written = writeObjectTree(outDir.toPath(), up, selected, factory);
            }
            String manifestJson = Json.object(
                    "ok", true,
                    "command", "export",
                    "package", packageInfo(file, up),
                    "outDir", outDir.getAbsolutePath(),
                    "mode", mode,
                    "count", written
            );
            Files.writeString(outDir.toPath().resolve("_package.json"), manifestJson, StandardCharsets.UTF_8);
            return manifestJson;
        }
    }

    static String exportEffects(File file, File outDir, String entryName, File systemDir) throws Exception {
        Files.createDirectories(outDir.toPath());
        Path classesDir = outDir.toPath().resolve("Classes");
        Files.createDirectories(classesDir);
        try (UnrealPackage up = new UnrealPackage(file, true)) {
            File sys = systemDir != null ? systemDir : file.getParentFile();
            UnrealSerializerFactory factory = null;
            if (sys != null && new File(sys, "Engine.u").isFile()) {
                factory = tryCreateFactory(sys);
                if (!EffectDecompiler.hasParticleTemplates(factory)) {
                    factory = null;
                } else {
                    EffectDecompiler.warmup(factory);
                }
            }
            Map<String, List<UnrealPackage.ExportEntry>> children = new LinkedHashMap<>();
            List<UnrealPackage.ExportEntry> emitters = new ArrayList<>();
            for (UnrealPackage.ExportEntry entry : up.getExportTable()) {
                UnrealPackage.Entry<?> outer = entry.getObjectPackage();
                if (outer != null && EffectDecompiler.isParticleObject(entry)) {
                    children.computeIfAbsent(outer.getObjectName().getName(), key -> new ArrayList<>()).add(entry);
                }
            }
            for (UnrealPackage.ExportEntry entry : up.getExportTable()) {
                if (!"Class".equalsIgnoreCase(EffectDecompiler.shortName(EffectDecompiler.safeClass(entry)))) {
                    continue;
                }
                boolean effectClass = EffectDecompiler.isEmitterClass(up, entry)
                        || EffectDecompiler.isSkillEffectClass(up, entry)
                        || children.containsKey(entry.getObjectName().getName());
                if (effectClass && (entryName == null || entryName.isBlank()
                        || entry.getObjectInnerFullName().equalsIgnoreCase(entryName)
                        || entry.getObjectName().getName().equalsIgnoreCase(entryName))) {
                    emitters.add(entry);
                }
            }
            Progress.report("exporting effects", 0, emitters.size());
            int written = 0;
            for (int i = 0; i < emitters.size(); i++) {
                UnrealPackage.ExportEntry entry = emitters.get(i);
                String text = EffectDecompiler.writeClass(
                        up,
                        entry,
                        children.getOrDefault(entry.getObjectName().getName(), List.of()),
                        factory
                );
                Files.writeString(classesDir.resolve(sanitize(entry.getObjectName().getName()) + ".uc"), text, StandardCharsets.UTF_8);
                written++;
                if ((i + 1) % 50 == 0) {
                    Progress.report("exporting effects", i + 1, emitters.size());
                }
            }
            String json = Json.object(
                    "ok", true,
                    "command", "export-effects",
                    "package", packageInfo(file, up),
                    "outDir", classesDir.toAbsolutePath().toString(),
                    "mode", "effects",
                    "count", written
            );
            Files.writeString(outDir.toPath().resolve("_package.json"), json, StandardCharsets.UTF_8);
            return json;
        }
    }

    /**
     * Lists Engine.Emitter actors on a map with world Location.
     * Optional --x/--y/--z/--radius filters to nearby emitters (for /loc checks).
     */
    static String mapEmitters(File file, File systemDir, Double x, Double y, Double z, Double radius) {
        try (UnrealPackage up = new UnrealPackage(file, true)) {
            List<Map<String, Object>> rows = new ArrayList<>();
            for (UnrealPackage.ExportEntry entry : up.getExportTable()) {
                String className = safeClass(entry);
                if (!"Engine.Emitter".equals(className)) {
                    continue;
                }
                float[] loc = null;
                String locationRaw = null;
                String tag = null;
                String error = null;
                try {
                    Map<String, String> props = EffectDecompiler.readTaggedProperties(up, entry);
                    locationRaw = props.get("Location");
                    tag = props.get("Tag");
                    loc = parseLocation(locationRaw);
                    if (loc == null) {
                        // retry without HasStack skip by reading raw again via Actor hint
                        loc = parseLocation(props.get("Location"));
                    }
                } catch (Exception e) {
                    error = e.getClass().getSimpleName() + ": " + e.getMessage();
                }
                double dist = Double.NaN;
                if (loc != null && x != null && y != null) {
                    double dz = z == null ? 0 : (loc[2] - z);
                    double dx = loc[0] - x;
                    double dy = loc[1] - y;
                    dist = z == null
                            ? Math.hypot(dx, dy)
                            : Math.sqrt(dx * dx + dy * dy + dz * dz);
                    if (radius != null && dist > radius) {
                        continue;
                    }
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("name", entry.getObjectName().getName());
                row.put("index", entry.getIndex());
                if (loc != null) {
                    row.put("x", loc[0]);
                    row.put("y", loc[1]);
                    row.put("z", loc[2]);
                } else {
                    row.put("x", null);
                    row.put("y", null);
                    row.put("z", null);
                }
                if (tag != null) {
                    row.put("tag", tag);
                }
                if (locationRaw != null && loc == null) {
                    row.put("locationRaw", locationRaw);
                }
                if (!Double.isNaN(dist)) {
                    row.put("distance", dist);
                }
                if (error != null) {
                    row.put("error", error);
                }
                rows.add(row);
            }
            if (x != null && y != null) {
                rows.sort(Comparator.comparingDouble(r -> {
                    Object d = r.get("distance");
                    return d instanceof Number n ? n.doubleValue() : Double.POSITIVE_INFINITY;
                }));
            } else {
                rows.sort(Comparator.comparing(r -> String.valueOf(r.get("name"))));
            }
            return Json.object(
                    "ok", true,
                    "command", "map-emitters",
                    "package", packageInfo(file, up),
                    "query", Json.object(
                            "x", x,
                            "y", y,
                            "z", z,
                            "radius", radius
                    ),
                    "count", rows.size(),
                    "emitters", rows
            );
        }
    }

    private static float[] parseLocation(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        // formats: (X=1.0,Y=2.0,Z=3.0) or (1.0,2.0,3.0)
        java.util.regex.Matcher named = java.util.regex.Pattern
                .compile("X\\s*=\\s*([-+0-9.eE]+).*?Y\\s*=\\s*([-+0-9.eE]+).*?Z\\s*=\\s*([-+0-9.eE]+)",
                        java.util.regex.Pattern.DOTALL)
                .matcher(raw);
        if (named.find()) {
            return new float[]{
                    Float.parseFloat(named.group(1)),
                    Float.parseFloat(named.group(2)),
                    Float.parseFloat(named.group(3))
            };
        }
        java.util.regex.Matcher plain = java.util.regex.Pattern
                .compile("\\(\\s*([-+0-9.eE]+)\\s*,\\s*([-+0-9.eE]+)\\s*,\\s*([-+0-9.eE]+)\\s*\\)")
                .matcher(raw);
        if (plain.find()) {
            return new float[]{
                    Float.parseFloat(plain.group(1)),
                    Float.parseFloat(plain.group(2)),
                    Float.parseFloat(plain.group(3))
            };
        }
        return null;
    }

    private static UnrealSerializerFactory createFactory(File systemDir) {
        File ini = new File(systemDir, "l2.ini");
        Environment environment;
        if (ini.isFile()) {
            environment = Environment.fromIni(ini);
        } else {
            environment = new Environment(systemDir, Arrays.asList("*.u", "*.ukx", "*.usx", "*.utx", "*.uax", "*.unr"));
        }
        return new UnrealSerializerFactory(environment);
    }

    static String dump(File file, String entryName, File systemDir) {
        try (UnrealPackage up = new UnrealPackage(file, true)) {
            UnrealPackage.ExportEntry entry = select(up, entryName).stream()
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("entry not found: " + entryName));
            byte[] raw = entry.getObjectRawDataExternally();
            String objectText = tryExtractScript(up, entry, raw, safeClass(entry));
            String dumpError = null;
            if (objectText == null && systemDir != null) {
                try {
                    objectText = dumpWithL2unreal(entry, systemDir);
                } catch (Exception e) {
                    dumpError = e.getClass().getSimpleName() + ": " + e.getMessage();
                }
            }
            return Json.object(
                    "ok", true,
                    "command", "dump",
                    "package", packageInfo(file, up),
                    "entry", Json.object(
                            "index", entry.getIndex(),
                            "name", entry.getObjectInnerFullName(),
                            "fullName", entry.getObjectFullName(),
                            "className", safeClass(entry),
                            "superClass", safeSuper(entry),
                            "size", entry.getSize(),
                            "offset", entry.getOffset(),
                            "flags", entry.getObjectFlags()
                    ),
                    "rawSize", raw.length,
                    "objectText", objectText,
                    "dumpError", dumpError,
                    "systemDir", systemDir == null ? null : systemDir.getAbsolutePath()
            );
        }
    }

    /**
     * Extracts the native UStaticMeshInstance ActorStaticLight array.
     * Engine serializes it as TArray&lt;record&gt;, where each 20-byte runtime record is:
     * UObject reference, TArray&lt;byte&gt; vertex mask, and one serialized int.
     */
    static String staticMeshMasks(File file, String entryName, File outDir, File systemDir) throws Exception {
        Files.createDirectories(outDir.toPath());
        try (UnrealPackage up = new UnrealPackage(file, true)) {
            UnrealPackage.ExportEntry entry = select(up, entryName).stream()
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("entry not found: " + entryName));
            if (!"StaticMeshInstance".equalsIgnoreCase(shortClass(safeClass(entry)))) {
                throw new IllegalArgumentException("entry is not StaticMeshInstance: " + entry.getObjectFullName());
            }

            UnrealSerializerFactory factory = createFactory(systemDir != null ? systemDir : file.getParentFile());
            acmi.l2.clientmod.unreal.core.Object object = factory.getOrCreateObject(entry);
            byte[] nativeData = object.unreadBytes == null ? new byte[0] : object.unreadBytes;
            Files.write(outDir.toPath().resolve("native.bin"), nativeData);

            List<MaskArrayCandidate> candidates = scanMaskArrays(nativeData);
            List<String> candidateJson = new ArrayList<>();
            for (int i = 0; i < candidates.size(); i++) {
                MaskArrayCandidate candidate = candidates.get(i);
                Path candidateDir = outDir.toPath().resolve("candidate_" + i + "_offset_" + candidate.offset);
                Files.createDirectories(candidateDir);
                StringBuilder csv = new StringBuilder("slot,vertex,enabled\n");
                List<String> slotJson = new ArrayList<>();
                for (int slot = 0; slot < candidate.masks.size(); slot++) {
                    byte[] mask = candidate.masks.get(slot);
                    Files.write(candidateDir.resolve("slot_" + slot + ".bin"), mask);
                    int setBits = 0;
                    for (int vertex = 0; vertex < mask.length * 8; vertex++) {
                        if ((mask[vertex >> 3] & (1 << (vertex & 7))) != 0) {
                            setBits++;
                            csv.append(slot).append(',').append(vertex).append(",1\n");
                        }
                    }
                    slotJson.add(Json.object(
                            "slot", slot,
                            "objectRef", candidate.objectRefs.get(slot),
                            "bytes", mask.length,
                            "setBits", setBits,
                            "fnv1a", String.format("%08X", fnv1a(mask)),
                            "tailValue", candidate.tailValues.get(slot)
                    ));
                }
                Files.writeString(candidateDir.resolve("masks.csv"), csv.toString(), StandardCharsets.UTF_8);
                candidateJson.add(Json.object(
                        "index", i,
                        "offset", candidate.offset,
                        "endOffset", candidate.endOffset,
                        "slotCount", candidate.masks.size(),
                        "maskBytes", candidate.masks.get(0).length,
                        "slots", Json.array(slotJson)
                ));
            }

            String result = Json.object(
                    "ok", true,
                    "command", "staticmesh-masks",
                    "package", packageInfo(file, up),
                    "entry", entry.getObjectFullName(),
                    "nativeBytes", nativeData.length,
                    "candidateCount", candidates.size(),
                    "candidates", Json.array(candidateJson),
                    "outDir", outDir.getAbsolutePath()
            );
            Files.writeString(outDir.toPath().resolve("result.json"), result, StandardCharsets.UTF_8);
            return result;
        }
    }

    /**
     * Exports all serialized per-instance ActorStaticLight masks from a map.
     * Rows retain actor name, mesh reference and transform so Unity can match
     * them to placed MeshFilters without relying on export-table ordering.
     */
    static String mapStaticMeshMasks(File file, File outFile, File systemDir) throws Exception {
        if (outFile.getParentFile() != null) {
            Files.createDirectories(outFile.getParentFile().toPath());
        }
        try (UnrealPackage up = new UnrealPackage(file, true)) {
            UnrealSerializerFactory factory = createFactory(systemDir != null ? systemDir : file.getParentFile());
            Map<String, UnrealPackage.ExportEntry> exportsByName = new LinkedHashMap<>();
            for (UnrealPackage.ExportEntry entry : up.getExportTable()) {
                exportsByName.put(entry.getObjectName().getName().toLowerCase(Locale.ROOT), entry);
            }

            List<Map<String, Object>> rows = new ArrayList<>();
            int actorCount = 0;
            int withMasks = 0;
            int missingInstance = 0;
            int noMasks = 0;
            for (UnrealPackage.ExportEntry actor : up.getExportTable()) {
                if (!"StaticMeshActor".equalsIgnoreCase(shortClass(safeClass(actor)))) {
                    continue;
                }
                actorCount++;
                Map<String, String> props = EffectDecompiler.readTaggedProperties(up, actor);
                String meshRef = props.get("StaticMesh");
                String instanceRef = props.get("StaticMeshInstance");
                if (meshRef == null || instanceRef == null) {
                    continue;
                }

                Map<String, Object> row = new LinkedHashMap<>();
                row.put("actor", actor.getObjectName().getName());
                row.put("actorExportIndex", actor.getIndex());
                row.put("mesh", referenceFullName(meshRef));
                row.put("instance", referenceObjectName(instanceRef));
                row.put("location", props.get("Location"));
                row.put("rotation", props.get("Rotation"));
                row.put("drawScale", props.get("DrawScale"));
                row.put("drawScale3D", props.get("DrawScale3D"));
                row.put("sunAffect", props.get("bSunAffect"));
                row.put("shadowCast", props.get("bShadowCast"));

                UnrealPackage.ExportEntry instance =
                        exportsByName.get(referenceObjectName(instanceRef).toLowerCase(Locale.ROOT));
                if (instance == null) {
                    missingInstance++;
                    row.put("error", "instance export not found");
                    rows.add(row);
                    continue;
                }

                try {
                    acmi.l2.clientmod.unreal.core.Object object = factory.getOrCreateObject(instance);
                    byte[] nativeData = object.unreadBytes == null ? new byte[0] : object.unreadBytes;
                    List<MaskArrayCandidate> candidates = scanMaskArrays(nativeData);
                    if (candidates.isEmpty()) {
                        noMasks++;
                        row.put("maskBytes", 0);
                        row.put("masks", List.of());
                    } else {
                        MaskArrayCandidate candidate = candidates.get(0);
                        List<String> encoded = new ArrayList<>(candidate.masks.size());
                        List<String> hashes = new ArrayList<>(candidate.masks.size());
                        List<Integer> setBits = new ArrayList<>(candidate.masks.size());
                        for (byte[] mask : candidate.masks) {
                            encoded.add(Base64.getEncoder().encodeToString(mask));
                            hashes.add(String.format("%08X", fnv1a(mask)));
                            int count = 0;
                            for (byte value : mask) {
                                count += Integer.bitCount(value & 0xff);
                            }
                            setBits.add(count);
                        }
                        row.put("nativeOffset", candidate.offset);
                        row.put("maskBytes", candidate.masks.get(0).length);
                        row.put("masks", encoded);
                        row.put("hashes", hashes);
                        row.put("setBits", setBits);
                        withMasks++;
                    }
                } catch (Exception e) {
                    noMasks++;
                    row.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
                }
                rows.add(row);

                if (actorCount % 250 == 0) {
                    Progress.report("static mesh masks", actorCount, up.getExportTable().size());
                }
            }

            String result = Json.object(
                    "ok", true,
                    "command", "map-staticmesh-masks",
                    "package", packageInfo(file, up),
                    "actorCount", actorCount,
                    "rowCount", rows.size(),
                    "withMasks", withMasks,
                    "missingInstance", missingInstance,
                    "noMasks", noMasks,
                    "actors", rows
            );
            Files.writeString(outFile.toPath(), result, StandardCharsets.UTF_8);
            return Json.object(
                    "ok", true,
                    "command", "map-staticmesh-masks",
                    "package", up.getPackageName(),
                    "actorCount", actorCount,
                    "rowCount", rows.size(),
                    "withMasks", withMasks,
                    "missingInstance", missingInstance,
                    "noMasks", noMasks,
                    "out", outFile.getAbsolutePath()
            );
        }
    }

    /**
     * Exports original L2 StaticMesh positions and normals for every unique
     * mesh referenced by StaticMeshActors in a map. Vector arrays are packed
     * as little-endian float32 xyz and Base64 encoded to keep the sidecar small.
     */
    static String mapStaticMeshVertices(File file, File outFile, File systemDir) throws Exception {
        if (outFile.getParentFile() != null) {
            Files.createDirectories(outFile.getParentFile().toPath());
        }
        try (UnrealPackage up = new UnrealPackage(file, true)) {
            UnrealSerializerFactory factory = createFactory(systemDir != null ? systemDir : file.getParentFile());
            Map<String, UnrealPackage.Entry<?>> importsByName = new LinkedHashMap<>();
            for (UnrealPackage.ImportEntry entry : up.getImportTable()) {
                importsByName.put(entry.getObjectInnerFullName().toLowerCase(Locale.ROOT), entry);
                importsByName.put(entry.getObjectFullName().toLowerCase(Locale.ROOT), entry);
            }

            Map<String, String> uniqueMeshes = new LinkedHashMap<>();
            for (UnrealPackage.ExportEntry actor : up.getExportTable()) {
                if (!"StaticMeshActor".equalsIgnoreCase(shortClass(safeClass(actor)))) {
                    continue;
                }
                Map<String, String> props = EffectDecompiler.readTaggedProperties(up, actor);
                String meshRef = referenceFullName(props.get("StaticMesh"));
                if (!meshRef.isBlank()) {
                    uniqueMeshes.putIfAbsent(meshRef.toLowerCase(Locale.ROOT), meshRef);
                }
            }

            List<Map<String, Object>> meshes = new ArrayList<>();
            int exported = 0;
            int failed = 0;
            int current = 0;
            for (String meshName : uniqueMeshes.values()) {
                current++;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("mesh", meshName);
                UnrealPackage.Entry<?> entry = importsByName.get(meshName.toLowerCase(Locale.ROOT));
                if (entry == null) {
                    row.put("error", "map import not found");
                    failed++;
                } else {
                    try {
                        acmi.l2.clientmod.unreal.core.Object object = factory.getOrCreateObject(entry);
                        if (!(object instanceof StaticMesh mesh)
                                || mesh.vertexStream == null
                                || mesh.vertexStream.vert == null) {
                            throw new IllegalStateException("resolved object is not a populated StaticMesh");
                        }
                        StaticMesh.StaticMeshVertex[] vertices = mesh.vertexStream.vert;
                        row.put("vertexCount", vertices.length);
                        // StaticMeshInstance colors and ActorStaticLight masks belong to
                        // the second index stream, not necessarily to the render stream.
                        // High-detail meshes can append split wedges with identical
                        // position/normal/UV; Unity remaps those wedges to these vertices.
                        row.put("lightingVertexCount", mesh.indexStream2 == null
                                || mesh.indexStream2.indices == null
                                ? vertices.length
                                : (int) Arrays.stream(mesh.indexStream2.indices).distinct().count());
                        row.put("positions", encodeMeshVectors(vertices, false));
                        row.put("normals", encodeMeshVectors(vertices, true));
                        if (mesh.UVStream != null && mesh.UVStream.length > 0
                                && mesh.UVStream[0].data != null
                                && mesh.UVStream[0].data.length == vertices.length) {
                            row.put("uv0", encodeMeshUv(mesh.UVStream[0].data));
                        }
                        exported++;
                    } catch (Exception e) {
                        row.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
                        failed++;
                    }
                }
                meshes.add(row);
                if (current % 100 == 0) {
                    Progress.report("static mesh vertices", current, uniqueMeshes.size());
                }
            }

            String result = Json.object(
                    "ok", failed == 0,
                    "command", "map-staticmesh-vertices",
                    "package", packageInfo(file, up),
                    "encoding", "base64 float32-le xyz",
                    "meshCount", uniqueMeshes.size(),
                    "exported", exported,
                    "failed", failed,
                    "meshes", meshes
            );
            Files.writeString(outFile.toPath(), result, StandardCharsets.UTF_8);
            return Json.object(
                    "ok", failed == 0,
                    "command", "map-staticmesh-vertices",
                    "package", up.getPackageName(),
                    "meshCount", uniqueMeshes.size(),
                    "exported", exported,
                    "failed", failed,
                    "out", outFile.getAbsolutePath()
            );
        }
    }

    private static String encodeMeshVectors(StaticMesh.StaticMeshVertex[] vertices, boolean normals) {
        ByteBuffer bytes = ByteBuffer.allocate(vertices.length * 12)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (StaticMesh.StaticMeshVertex vertex : vertices) {
            acmi.l2.clientmod.unreal.core.Object.Vector value = normals ? vertex.normal : vertex.pos;
            bytes.putFloat(value.x);
            bytes.putFloat(value.y);
            bytes.putFloat(value.z);
        }
        return Base64.getEncoder().encodeToString(bytes.array());
    }

    private static String encodeMeshUv(StaticMesh.MeshUVFloat[] uv) {
        ByteBuffer bytes = ByteBuffer.allocate(uv.length * 8)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (StaticMesh.MeshUVFloat value : uv) {
            bytes.putFloat(value.u);
            bytes.putFloat(value.v);
        }
        return Base64.getEncoder().encodeToString(bytes.array());
    }

    private static String referenceObjectName(String value) {
        String name = referenceFullName(value);
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(dot + 1) : name;
    }

    private static String referenceFullName(String value) {
        if (value == null) {
            return "";
        }
        int lastQuote = value.lastIndexOf('\'');
        int firstQuote = value.indexOf('\'');
        return firstQuote >= 0 && lastQuote > firstQuote
                ? value.substring(firstQuote + 1, lastQuote)
                : value;
    }

    private static List<MaskArrayCandidate> scanMaskArrays(byte[] data) {
        List<MaskArrayCandidate> result = new ArrayList<>();
        for (int start = 0; start < data.length; start++) {
            CompactInt count = readCompactInt(data, start);
            if (count == null || count.value != 8) {
                continue;
            }
            int cursor = count.next;
            MaskArrayCandidate candidate = new MaskArrayCandidate(start);
            boolean valid = true;
            int maskBytes = -1;
            for (int slot = 0; slot < 8; slot++) {
                CompactInt objectRef = readCompactInt(data, cursor);
                if (objectRef == null) {
                    valid = false;
                    break;
                }
                cursor = objectRef.next;
                CompactInt length = readCompactInt(data, cursor);
                if (length == null || length.value <= 0 || length.value > 1_000_000) {
                    valid = false;
                    break;
                }
                cursor = length.next;
                if (maskBytes < 0) {
                    maskBytes = length.value;
                } else if (length.value != maskBytes) {
                    valid = false;
                    break;
                }
                if (cursor + length.value + 4 > data.length) {
                    valid = false;
                    break;
                }
                candidate.objectRefs.add(objectRef.value);
                candidate.masks.add(Arrays.copyOfRange(data, cursor, cursor + length.value));
                cursor += length.value;
                candidate.tailValues.add(readIntLE(data, cursor));
                cursor += 4;
            }
            if (valid && candidate.masks.size() == 8) {
                candidate.endOffset = cursor;
                result.add(candidate);
            }
        }
        return result;
    }

    private static CompactInt readCompactInt(byte[] data, int offset) {
        if (offset < 0 || offset >= data.length) {
            return null;
        }
        int first = data[offset] & 0xff;
        boolean negative = (first & 0x80) != 0;
        int value = first & 0x3f;
        int shift = 6;
        int cursor = offset + 1;
        boolean more = (first & 0x40) != 0;
        for (int i = 0; more && i < 4; i++) {
            if (cursor >= data.length) {
                return null;
            }
            int next = data[cursor++] & 0xff;
            more = (next & 0x80) != 0;
            value |= (next & 0x7f) << shift;
            shift += 7;
        }
        if (more) {
            return null;
        }
        return new CompactInt(negative ? -value : value, cursor);
    }

    private static int readIntLE(byte[] data, int offset) {
        return (data[offset] & 0xff)
                | ((data[offset + 1] & 0xff) << 8)
                | ((data[offset + 2] & 0xff) << 16)
                | ((data[offset + 3] & 0xff) << 24);
    }

    private static int fnv1a(byte[] data) {
        int hash = 0x811c9dc5;
        for (byte value : data) {
            hash ^= value & 0xff;
            hash *= 0x01000193;
        }
        return hash;
    }

    private record CompactInt(int value, int next) {
    }

    private static final class MaskArrayCandidate {
        final int offset;
        int endOffset;
        final List<Integer> objectRefs = new ArrayList<>();
        final List<byte[]> masks = new ArrayList<>();
        final List<Integer> tailValues = new ArrayList<>();

        MaskArrayCandidate(int offset) {
            this.offset = offset;
        }
    }

    private static String dumpWithL2unreal(UnrealPackage.ExportEntry entry, File systemDir) {
        UnrealSerializerFactory factory = createFactory(systemDir);
        acmi.l2.clientmod.unreal.core.Object object = factory.getOrCreateObject(entry);
        CharSequence text = EffectDecompiler.L2peStyle.decompileProperties(object, factory, 0);
        if (text != null && text.length() > 0) {
            return text.toString();
        }
        return String.valueOf(object);
    }

    private static List<UnrealPackage.ExportEntry> select(UnrealPackage up, String entryName) {
        if (entryName == null || entryName.isBlank()) {
            return new ArrayList<>(up.getExportTable());
        }
        String needle = entryName.toLowerCase(Locale.ROOT);
        List<UnrealPackage.ExportEntry> exact = new ArrayList<>();
        List<UnrealPackage.ExportEntry> found = new ArrayList<>();
        for (UnrealPackage.ExportEntry entry : up.getExportTable()) {
            if (entry.getObjectInnerFullName().equalsIgnoreCase(entryName)
                    || entry.getObjectFullName().equalsIgnoreCase(entryName)
                    || entry.getObjectName().getName().equalsIgnoreCase(entryName)) {
                exact.add(entry);
            } else if (entry.getObjectInnerFullName().toLowerCase(Locale.ROOT).contains(needle)) {
                found.add(entry);
            }
        }
        if (!exact.isEmpty()) {
            return exact;
        }
        if (found.isEmpty()) {
            throw new IllegalArgumentException("entry not found: " + entryName);
        }
        return found;
    }

    private static String packageInfo(File file, UnrealPackage up) {
        return Json.object(
                "name", up.getPackageName(),
                "path", file.getAbsolutePath(),
                "version", up.getVersion(),
                "license", up.getLicense(),
                "flags", up.getFlags(),
                "nameCount", up.getNameTable().size(),
                "exportCount", up.getExportTable().size(),
                "importCount", up.getImportTable().size()
        );
    }

    private static String safeClass(UnrealPackage.ExportEntry entry) {
        try {
            return entry.getFullClassName();
        } catch (Exception e) {
            return "Unknown";
        }
    }

    private static String safeSuper(UnrealPackage.ExportEntry entry) {
        try {
            UnrealPackage.Entry<?> parent = entry.getObjectSuperClass();
            return parent == null ? null : parent.getObjectFullName();
        } catch (Exception e) {
            return null;
        }
    }

    private static String shortClass(String className) {
        int dot = className.lastIndexOf('.');
        return dot < 0 ? className : className.substring(dot + 1);
    }

    private static void writeIndexes(Path outDir, File file, UnrealPackage up) throws Exception {
        List<String> exports = new ArrayList<>(up.getExportTable().size());
        for (UnrealPackage.ExportEntry entry : up.getExportTable()) {
            exports.add(Json.object(
                    "index", entry.getIndex(),
                    "name", entry.getObjectInnerFullName(),
                    "fullName", entry.getObjectFullName(),
                    "className", safeClass(entry),
                    "superClass", safeSuper(entry),
                    "size", entry.getSize(),
                    "offset", entry.getOffset(),
                    "flags", entry.getObjectFlags()
            ));
        }
        List<String> imports = new ArrayList<>(up.getImportTable().size());
        for (UnrealPackage.ImportEntry entry : up.getImportTable()) {
            imports.add(Json.object(
                    "index", entry.getIndex(),
                    "name", entry.getObjectInnerFullName(),
                    "className", entry.getFullClassName()
            ));
        }
        StringBuilder names = new StringBuilder();
        for (UnrealPackage.NameEntry name : up.getNameTable()) {
            names.append(name.getName()).append('\n');
        }
        Files.writeString(outDir.resolve("_package.json"), packageInfo(file, up), StandardCharsets.UTF_8);
        Files.writeString(outDir.resolve("_exports.json"), Json.array(exports), StandardCharsets.UTF_8);
        Files.writeString(outDir.resolve("_imports.json"), Json.array(imports), StandardCharsets.UTF_8);
        Files.writeString(outDir.resolve("_names.txt"), names.toString(), StandardCharsets.UTF_8);
    }

    private static int writeScriptClasses(Path outDir, UnrealPackage up, List<UnrealPackage.ExportEntry> scripts) throws Exception {
        Path classesDir = outDir.resolve("Classes");
        Files.createDirectories(classesDir);
        ClassIndex classIndex = ClassIndex.build(up);
        Progress.report("exporting scripts", 0, scripts.size());
        int written = 0;
        StringBuilder index = new StringBuilder();
        for (int i = 0; i < scripts.size(); i++) {
            UnrealPackage.ExportEntry entry = scripts.get(i);
            String className = scriptClassName(entry);
            String source = null;
            if (entry.getSize() > 16) {
                source = tryExtractScript(up, entry, entry.getObjectRawDataExternally(), safeClass(entry));
            }
            if (!isUsableScript(source)) {
                source = reconstructClass(className, classIndex);
            }
            if (source == null || source.isBlank()) {
                continue;
            }
            Path uc = classesDir.resolve(sanitize(className) + ".uc");
            Files.writeString(uc, normalizeNewlines(source), StandardCharsets.UTF_8);
            index.append(className).append('\t').append(uc.getFileName()).append('\n');
            written++;
            if ((i + 1) % 20 == 0) {
                Progress.report("exporting scripts", i + 1, scripts.size());
            }
        }
        Files.writeString(outDir.resolve("_scripts.txt"), index.toString(), StandardCharsets.UTF_8);
        return written;
    }

    private static boolean isUsableScript(String source) {
        if (source == null || source.isBlank()) {
            return false;
        }
        String lower = source.toLowerCase(Locale.ROOT);
        return lower.contains("class ") || lower.contains("function ") || lower.contains("event ");
    }

    private static final class ClassIndex {
        final Map<String, UnrealPackage.ExportEntry> classes = new LinkedHashMap<>();
        final Map<String, List<UnrealPackage.ExportEntry>> members = new LinkedHashMap<>();

        static ClassIndex build(UnrealPackage up) {
            ClassIndex index = new ClassIndex();
            for (UnrealPackage.ExportEntry entry : up.getExportTable()) {
                String name = entry.getObjectInnerFullName();
                String kind = shortClass(safeClass(entry));
                if ("Class".equals(kind) && name.indexOf('.') < 0) {
                    index.classes.put(name, entry);
                }
                int dot = name.indexOf('.');
                if (dot > 0) {
                    String owner = name.substring(0, dot);
                    index.members.computeIfAbsent(owner, key -> new ArrayList<>()).add(entry);
                }
            }
            return index;
        }
    }

    private static String reconstructClass(String className, ClassIndex index) {
        UnrealPackage.ExportEntry classEntry = index.classes.get(className);
        String superName = classEntry == null ? null : shortClass(safeSuper(classEntry));
        StringBuilder uc = new StringBuilder();
        uc.append("// Reconstructed: ScriptText in this .u is stripped (stub only).\n");
        uc.append("class ").append(className);
        if (superName != null && !superName.isBlank() && !superName.equalsIgnoreCase("Class")) {
            uc.append(" extends ").append(superName);
        }
        uc.append(";\r\n\r\n");

        List<UnrealPackage.ExportEntry> members = index.members.getOrDefault(className, List.of());
        List<UnrealPackage.ExportEntry> consts = new ArrayList<>();
        List<UnrealPackage.ExportEntry> enums = new ArrayList<>();
        List<UnrealPackage.ExportEntry> structs = new ArrayList<>();
        List<UnrealPackage.ExportEntry> vars = new ArrayList<>();
        List<UnrealPackage.ExportEntry> functions = new ArrayList<>();
        for (UnrealPackage.ExportEntry member : members) {
            String inner = member.getObjectInnerFullName();
            if (inner.equalsIgnoreCase(className + ".ScriptText")) {
                continue;
            }
            if (memberDepth(inner) != 2) {
                continue;
            }
            String kind = shortClass(safeClass(member));
            switch (kind) {
                case "Const" -> consts.add(member);
                case "Enum" -> enums.add(member);
                case "Struct" -> structs.add(member);
                case "Function" -> functions.add(member);
                case "State" -> { }
                default -> {
                    if (kind.endsWith("Property")) {
                        vars.add(member);
                    }
                }
            }
        }

        for (UnrealPackage.ExportEntry entry : consts) {
            uc.append("const ").append(memberName(entry)).append(";\r\n");
        }
        if (!consts.isEmpty()) {
            uc.append("\r\n");
        }
        for (UnrealPackage.ExportEntry entry : enums) {
            uc.append("enum ").append(memberName(entry)).append("\r\n{\r\n};\r\n\r\n");
        }
        for (UnrealPackage.ExportEntry entry : structs) {
            uc.append("struct ").append(memberName(entry)).append("\r\n{\r\n};\r\n\r\n");
        }
        for (UnrealPackage.ExportEntry entry : vars) {
            uc.append("var ").append(propertyType(safeClass(entry))).append(' ').append(memberName(entry)).append(";\r\n");
        }
        if (!vars.isEmpty()) {
            uc.append("\r\n");
        }
        for (UnrealPackage.ExportEntry entry : functions) {
            uc.append("function ").append(memberName(entry)).append("();\r\n");
        }
        uc.append("\r\ndefaultproperties\r\n{\r\n}\r\n");
        return uc.toString();
    }

    private static int memberDepth(String innerName) {
        int depth = 1;
        for (int i = 0; i < innerName.length(); i++) {
            if (innerName.charAt(i) == '.') {
                depth++;
            }
        }
        return depth;
    }

    private static String memberName(UnrealPackage.ExportEntry entry) {
        String name = entry.getObjectInnerFullName();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(dot + 1);
    }

    private static String propertyType(String className) {
        return switch (shortClass(className)) {
            case "IntProperty" -> "int";
            case "StrProperty" -> "string";
            case "BoolProperty" -> "bool";
            case "FloatProperty" -> "float";
            case "ByteProperty" -> "byte";
            case "NameProperty" -> "name";
            case "ArrayProperty" -> "array<object>";
            case "ObjectProperty" -> "Object";
            case "StructProperty" -> "struct";
            case "DelegateProperty" -> "delegate";
            default -> shortClass(className).replace("Property", "");
        };
    }

    private static int writeObjectTree(Path outDir, UnrealPackage up, List<UnrealPackage.ExportEntry> selected, UnrealSerializerFactory factory) throws Exception {
        Progress.report("exporting", 0, selected.size());
        int i = 0;
        for (UnrealPackage.ExportEntry entry : selected) {
            writeObjectFiles(outDir, up, entry, factory);
            i++;
            if (i % 200 == 0) {
                Progress.report("exporting", i, selected.size());
            }
        }
        return selected.size();
    }

    private static boolean isScriptText(UnrealPackage.ExportEntry entry) {
        String name = entry.getObjectInnerFullName().toLowerCase(Locale.ROOT);
        String cls = safeClass(entry).toLowerCase(Locale.ROOT);
        return cls.endsWith(".textbuffer") || cls.equals("textbuffer")
                || name.endsWith(".scripttext") || name.equals("scripttext");
    }

    private static String scriptClassName(UnrealPackage.ExportEntry entry) {
        String name = entry.getObjectInnerFullName();
        int dot = name.lastIndexOf('.');
        if (dot > 0 && name.substring(dot + 1).equalsIgnoreCase("ScriptText")) {
            return name.substring(0, dot);
        }
        if (name.equalsIgnoreCase("ScriptText")) {
            UnrealPackage.Entry<?> outer = entry.getObjectPackage();
            return outer == null ? name : outer.getObjectInnerFullName();
        }
        return name;
    }

    private static String normalizeNewlines(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n').replace("\n", "\r\n");
    }

    private static void writeObjectFiles(Path outDir, UnrealPackage up, UnrealPackage.ExportEntry entry, UnrealSerializerFactory factory) throws Exception {
        String classFolder = sanitize(shortClass(safeClass(entry)));
        Path dir = outDir.resolve(classFolder);
        Files.createDirectories(dir);
        String baseName = sanitize(entry.getObjectInnerFullName());
        byte[] raw = entry.getObjectRawDataExternally();
        Files.write(dir.resolve(baseName + ".bin"), raw);
        Files.writeString(dir.resolve(baseName + ".uc"), buildDecompileText(up, entry, factory, raw), StandardCharsets.UTF_8);
    }

    private static String buildDecompileText(UnrealPackage up, UnrealPackage.ExportEntry entry, UnrealSerializerFactory factory, byte[] raw) {
        String className = safeClass(entry);
        StringBuilder text = new StringBuilder();
        text.append("class ").append(shortClass(className));
        if (safeSuper(entry) != null) {
            text.append(" extends ").append(shortClass(safeSuper(entry)));
        }
        text.append('\n');
        text.append("// package ").append(up.getPackageName()).append('\n');
        text.append("// fullName ").append(entry.getObjectFullName()).append('\n');
        text.append("// class ").append(className).append('\n');
        text.append("// index ").append(entry.getIndex())
                .append(" size ").append(entry.getSize())
                .append(" offset ").append(entry.getOffset())
                .append(" flags 0x").append(Integer.toHexString(entry.getObjectFlags()))
                .append('\n');

        String script = tryExtractScript(up, entry, raw, className);
        if (script != null && !script.isBlank()) {
            text.append('\n').append(script);
            if (!script.endsWith("\n")) {
                text.append('\n');
            }
        }

        if (factory != null) {
            try {
                Object object = factory.getOrCreateObject(entry);
                text.append("\ndefaultproperties\n{\n");
                text.append(object);
                text.append("\n}\n");
            } catch (Exception e) {
                text.append("\n// L2unreal: ").append(e.getClass().getSimpleName());
                if (e.getMessage() != null) {
                    text.append(": ").append(e.getMessage());
                }
                text.append('\n');
            }
        }
        return text.toString();
    }

    private static String tryExtractScript(UnrealPackage up, UnrealPackage.ExportEntry entry, byte[] raw, String className) {
        String name = entry.getObjectInnerFullName().toLowerCase(Locale.ROOT);
        String cls = className.toLowerCase(Locale.ROOT);
        boolean likely = cls.contains("textbuffer") || name.endsWith("scripttext") || name.contains(".scripttext");
        if (!likely || raw.length < 8) {
            return null;
        }
        try {
            RandomAccess buffer = RandomAccess.randomAccess(
                    ByteBuffer.wrap(raw),
                    entry.getObjectInnerFullName(),
                    up.getFile().getCharset(),
                    0
            );
            buffer.readCompactInt();
            buffer.readInt();
            buffer.readInt();
            return buffer.readLine();
        } catch (Exception e) {
            return null;
        }
    }

    private static UnrealSerializerFactory tryCreateFactory(File systemDir) {
        if (systemDir == null || !systemDir.exists()) {
            return null;
        }
        try {
            File ini = new File(systemDir, "l2.ini");
            Environment environment = ini.isFile()
                    ? Environment.fromIni(ini)
                    : new Environment(systemDir, Arrays.asList("*.u", "*.ukx", "*.usx", "*.utx", "*.uax"));
            return new UnrealSerializerFactory(environment);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Builds the normals CalcLight reads. Heights come from the G16 TerrainMap.
     * UpdateVertices stores two face normals per quad, and GetVertexNormal sums
     * the quad at the vertex with the quads to the left and above.
     * <p>
     * EMERGENCY ONLY. The L2IG written here is a ray rebake, not the terrain
     * sun grid to ship. Take the grid with Output/ExtractStoredIntensity.java:
     * the 8x17x17 windows are already stored on each TerrainSector.
     * This rebake misses BSP brushes and hardcodes azimuth and tilt.
     */
    static String terrainNormals(File mapFile, File outFile, File systemDir, File gridFile) throws Exception {
        if (outFile.getParentFile() != null) {
            Files.createDirectories(outFile.getParentFile().toPath());
        }
        SunFrame frame = loadSunFrame(mapFile, systemDir);
        ByteBuffer out = ByteBuffer.allocate(16 + frame.normals.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        out.put((byte) 'L').put((byte) '2').put((byte) 'N').put((byte) 'M');
        out.putInt(1);
        out.putInt(frame.vertices);
        out.putInt(0);
        for (float value : frame.normals) {
            out.putFloat(value);
        }
        Files.write(outFile.toPath(), out.array());

        int probe = (64 * frame.vertices + 64) * 3;
        File intensityFile = gridFile != null ? gridFile : new File(outFile.getParentFile(), "L2TerrainIntensityGrid.bin");
        int[] slotBytes = writeIntensityGrid(
                intensityFile, frame.normals, frame.vertices, frame.heights, frame.quads, frame.scale, frame.origin, frame.shadow);
        return Json.object(
                "ok", true,
                "command", "terrain-normals",
                "map", mapFile.getAbsolutePath(),
                "out", outFile.getAbsolutePath(),
                "quads", frame.quads,
                "vertices", frame.vertices,
                "scale", Json.array(java.util.List.of(frame.scale[0], frame.scale[1], frame.scale[2])),
                "height64", java.util.List.of(
                        heightAt(frame.heights, frame.quads, 63, 63), heightAt(frame.heights, frame.quads, 64, 63), heightAt(frame.heights, frame.quads, 65, 63),
                        heightAt(frame.heights, frame.quads, 63, 64), heightAt(frame.heights, frame.quads, 64, 64), heightAt(frame.heights, frame.quads, 65, 64),
                        heightAt(frame.heights, frame.quads, 63, 65), heightAt(frame.heights, frame.quads, 64, 65), heightAt(frame.heights, frame.quads, 65, 65)
                ),
                "normal64", Json.array(java.util.List.of(frame.normals[probe], frame.normals[probe + 1], frame.normals[probe + 2])),
                "grid", intensityFile.getAbsolutePath(),
                "origin", Json.array(java.util.List.of(frame.origin[0], frame.origin[1], frame.origin[2])),
                "maskOrigin", Json.array(java.util.List.of(
                        (0f - frame.origin[0]) * frame.scale[0],
                        (0f - frame.origin[1]) * frame.scale[1])),
                "triangles", frame.shadow.triangleCount,
                "slot64", java.util.List.of(slotBytes[0], slotBytes[1], slotBytes[2], slotBytes[3], slotBytes[4], slotBytes[5], slotBytes[6], slotBytes[7])
        );
    }

    /**
     * EMERGENCY ONLY. Do not ship this grid and do not write it over the
     * stored terrain windows. Take the sun mask with
     * Output/ExtractStoredIntensity.java.
     * Checked on 17_25: the shadow sits about half a meter off the tree.
     * The original covers the trunk from top to bottom and is only slightly
     * shifted, so this sun height is not the client's.
     */
    static String terrainFan(File mapFile, File gridFile, File systemDir, File storedFile) throws Exception {
        SunFrame frame = loadSunFrame(mapFile, systemDir);
        int[] fanMean = new int[8];
        int[] oneMean = new int[8];
        int[] fanExact = new int[8];
        int[] oneExact = new int[8];
        writeFanGrid(gridFile, frame, storedFile, fanMean, oneMean, fanExact, oneExact);
        int fanSum = 0;
        int oneSum = 0;
        for (int slot = 0; slot < 8; slot++) {
            fanSum += fanMean[slot];
            oneSum += oneMean[slot];
        }
        return Json.object(
                "ok", true,
                "emergency", true,
                "command", "terrain-fan",
                "map", mapFile.getAbsolutePath(),
                "grid", gridFile.getAbsolutePath(),
                "stored", storedFile == null ? "" : storedFile.getAbsolutePath(),
                "triangles", frame.shadow.triangleCount,
                "fanMeanAbs", fanSum / 8,
                "oneRayMeanAbs", oneSum / 8,
                "fanExact", java.util.List.of(fanExact[0], fanExact[1], fanExact[2], fanExact[3], fanExact[4], fanExact[5], fanExact[6], fanExact[7]),
                "oneExact", java.util.List.of(oneExact[0], oneExact[1], oneExact[2], oneExact[3], oneExact[4], oneExact[5], oneExact[6], oneExact[7]),
                "fanSlotMean", java.util.List.of(fanMean[0], fanMean[1], fanMean[2], fanMean[3], fanMean[4], fanMean[5], fanMean[6], fanMean[7]),
                "oneSlotMean", java.util.List.of(oneMean[0], oneMean[1], oneMean[2], oneMean[3], oneMean[4], oneMean[5], oneMean[6], oneMean[7])
        );
    }

    private static SunFrame loadSunFrame(File mapFile, File systemDir) throws Exception {
        UnrealSerializerFactory factory = createFactory(systemDir);
        try (UnrealPackage up = new UnrealPackage(mapFile, true)) {
            UnrealPackage.ExportEntry entry = select(up, "TerrainInfo0").stream()
                    .filter(item -> "TerrainInfo".equalsIgnoreCase(shortClass(safeClass(item))))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("TerrainInfo0 not found"));
            acmi.l2.clientmod.unreal.core.Object terrain = factory.getOrCreateObject(entry);
            L2Property scaleProperty = property(terrain, "TerrainScale");
            L2Property mapProperty = property(terrain, "TerrainMap");
            L2Property edgeProperty = property(terrain, "EdgeTurnBitmap");
            if (scaleProperty == null || mapProperty == null || edgeProperty == null) {
                throw new IllegalArgumentException("TerrainInfo is missing TerrainScale, TerrainMap or EdgeTurnBitmap");
            }

            float[] scale = readScale(scaleProperty);
            UnrealPackage.Entry mapReference = up.objectReference(((Number) mapProperty.getAt(0)).intValue());
            Texture heightTexture = (Texture) factory.getOrCreateObject(mapReference);
            if (heightTexture.mipMaps == null || heightTexture.mipMaps.length == 0 || heightTexture.mipMaps[0].data == null) {
                throw new IllegalArgumentException("height texture has no mip");
            }
            byte[] mip = heightTexture.mipMaps[0].data;
            int quads = (int) Math.round(Math.sqrt(mip.length / 2.0));
            if (quads * quads * 2 != mip.length) {
                throw new IllegalArgumentException("height mip is not a square G16 image: " + mip.length);
            }
            int vertices = quads + 1;
            int[] heights = new int[quads * quads];
            ByteBuffer buffer = ByteBuffer.wrap(mip).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < heights.length; i++) {
                heights[i] = Short.toUnsignedInt(buffer.getShort());
            }
            int[] edges = new int[edgeProperty.getSize()];
            for (int i = 0; i < edges.length; i++) {
                edges[i] = asInt(edgeProperty.getAt(i));
            }

            float[] positions = new float[vertices * vertices * 3];
            for (int y = 0; y < vertices; y++) {
                for (int x = 0; x < vertices; x++) {
                    int index = (y * vertices + x) * 3;
                    positions[index] = x * scale[0];
                    positions[index + 1] = y * scale[1];
                    positions[index + 2] = heightAt(heights, quads, x, y) * (scale[2] / 256f);
                }
            }

            float[] faces = new float[vertices * vertices * 6];
            for (int y = 1; y < vertices; y++) {
                for (int x = 1; x < vertices; x++) {
                    int qx = x - 1;
                    int qy = y - 1;
                    int destination = (qy * vertices + qx) * 6;
                    boolean turned = edgeBit(edges, quads, qx, qy);
                    float[] first;
                    float[] second;
                    if (turned) {
                        first = faceNormal(positions, vertices, x - 1, y - 1, x - 1, y, x, y - 1);
                        second = faceNormal(positions, vertices, x - 1, y, x, y, x, y - 1);
                    } else {
                        first = faceNormal(positions, vertices, x - 1, y - 1, x, y, x, y - 1);
                        second = faceNormal(positions, vertices, x - 1, y - 1, x - 1, y, x, y);
                    }
                    System.arraycopy(first, 0, faces, destination, 3);
                    System.arraycopy(second, 0, faces, destination + 3, 3);
                }
            }

            float[] normals = new float[vertices * vertices * 3];
            for (int y = 0; y < vertices; y++) {
                for (int x = 0; x < vertices; x++) {
                    float sx = 0f;
                    float sy = 0f;
                    float sz = 0f;
                    float[] accumulated = new float[3];
                    addFaces(faces, vertices, x, y, accumulated);
                    sx += accumulated[0];
                    sy += accumulated[1];
                    sz += accumulated[2];
                    if (x > 0) {
                        addFaces(faces, vertices, x - 1, y, accumulated);
                    }
                    if (y > 0) {
                        addFaces(faces, vertices, x, y - 1, accumulated);
                    }
                    if (x > 0 && y > 0) {
                        addFaces(faces, vertices, x - 1, y - 1, accumulated);
                    }
                    sx = -accumulated[0];
                    sy = -accumulated[1];
                    sz = -accumulated[2];
                    float[] normal = normalize(sx, sy, sz);
                    int index = (y * vertices + x) * 3;
                    normals[index] = normal[0];
                    normals[index + 1] = normal[1];
                    normals[index + 2] = normal[2];
                }
            }

            float[] origin = TerrainSunShadow.readOrigin(
                    EffectDecompiler.readTaggedProperties(up, entry),
                    entry.getObjectRawDataExternally(),
                    terrain.unreadBytes);
            TerrainSunShadow shadow = TerrainSunShadow.load(up, factory);
            return new SunFrame(normals, vertices, heights, quads, scale, origin, shadow);
        }
    }

    static String shadowThreshold(
            File mapFile,
            File systemDir,
            File normalsFile,
            File currentGrid,
            File trialFile) throws Exception {
        byte[] currentFile = Files.readAllBytes(currentGrid.toPath());
        ByteBuffer current = ByteBuffer.wrap(currentFile).order(ByteOrder.LITTLE_ENDIAN);
        if (current.remaining() < 16
                || current.get() != (byte) 'L'
                || current.get() != (byte) '2'
                || current.get() != (byte) 'I'
                || current.get() != (byte) 'G') {
            throw new IllegalArgumentException("current grid is not L2IG");
        }
        int gridVersion = current.getInt();
        int gridSize = current.getInt();
        int gridSlots = current.getInt();
        if (gridVersion != 2 || gridSlots != 8) {
            throw new IllegalArgumentException("current grid is not 8-slot version 2");
        }
        int gridPlane = gridSize * gridSize;
        byte[][] stored = new byte[gridSlots][gridPlane];
        float[] storedHours = new float[gridSlots];
        for (int slot = 0; slot < gridSlots; slot++) {
            storedHours[slot] = current.getFloat();
            current.get(stored[slot]);
            current.position(current.position() + gridPlane);
        }

        UnrealSerializerFactory factory = createFactory(systemDir);
        try (UnrealPackage up = new UnrealPackage(mapFile, true)) {
            UnrealPackage.ExportEntry entry = select(up, "TerrainInfo0").stream()
                    .filter(item -> "TerrainInfo".equalsIgnoreCase(shortClass(safeClass(item))))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("TerrainInfo0 not found"));
            acmi.l2.clientmod.unreal.core.Object terrain = factory.getOrCreateObject(entry);
            L2Property scaleProperty = property(terrain, "TerrainScale");
            L2Property mapProperty = property(terrain, "TerrainMap");
            if (scaleProperty == null || mapProperty == null) {
                throw new IllegalArgumentException("TerrainInfo is missing TerrainScale or TerrainMap");
            }
            float[] scale = readScale(scaleProperty);
            float[] origin = TerrainSunShadow.readOrigin(EffectDecompiler.readTaggedProperties(up, entry));
            UnrealPackage.Entry<?> mapReference = up.objectReference(((Number) mapProperty.getAt(0)).intValue());
            Texture heightTexture = (Texture) factory.getOrCreateObject(mapReference);
            byte[] mip = heightTexture.mipMaps[0].data;
            int quads = (int) Math.round(Math.sqrt(mip.length / 2.0));
            int[] heights = new int[quads * quads];
            ByteBuffer heightBuffer = ByteBuffer.wrap(mip).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < heights.length; i++) {
                heights[i] = Short.toUnsignedInt(heightBuffer.getShort());
            }
            ByteBuffer normalFile = ByteBuffer.wrap(Files.readAllBytes(normalsFile.toPath())).order(ByteOrder.LITTLE_ENDIAN);
            if (normalFile.remaining() < 16
                    || normalFile.get() != (byte) 'L'
                    || normalFile.get() != (byte) '2'
                    || normalFile.get() != (byte) 'N'
                    || normalFile.get() != (byte) 'M') {
                throw new IllegalArgumentException("normals file is not L2NM");
            }
            int normalVersion = normalFile.getInt();
            int vertices = normalFile.getInt();
            normalFile.getInt();
            if (normalVersion != 1 || vertices != quads + 1 || vertices != gridSize) {
                throw new IllegalArgumentException("normals header does not match the height map");
            }
            float[] normalValues = new float[vertices * vertices * 3];
            for (int i = 0; i < normalValues.length; i++) {
                normalValues[i] = normalFile.getFloat();
            }

            TerrainSunShadow shadow = TerrainSunShadow.load(up, factory);
            final int slots = 8;
            final float rayLength = TerrainSunShadow.RAY_LENGTH;
            byte[][] loosePlanes = new byte[slots][vertices * vertices];
            int[] flips = new int[slots];
            int[] mismatches = new int[slots];
            List<Map<String, Object>> probes = new ArrayList<>();
            int[][] probeCells = {{195, 209}, {196, 209}, {64, 64}};
            for (int slot = 0; slot < slots; slot++) {
                float hours = 24f * (slot + 0.5f) / slots;
                float[] direction = safeDirection(hours, Float.intBitsToFloat(0x43340000), Float.intBitsToFloat(0x41F00000));
                int storedSlot = slot;
                float hourDistance = Math.abs(storedHours[slot] - hours);
                for (int candidate = 0; candidate < slots; candidate++) {
                    float distance = Math.abs(storedHours[candidate] - hours);
                    if (distance < hourDistance) {
                        hourDistance = distance;
                        storedSlot = candidate;
                    }
                }
                for (int y = 0; y < vertices; y++) {
                    for (int x = 0; x < vertices; x++) {
                        int index = y * vertices + x;
                        int normalIndex = index * 3;
                        float nx = normalValues[normalIndex];
                        float ny = normalValues[normalIndex + 1];
                        float nz = normalValues[normalIndex + 2];
                        int open = intensityByte(direction, nx, ny, nz);
                        int strictByte = open;
                        int looseByte = open;
                        if (open > 0) {
                            float wx = (x - origin[0]) * scale[0];
                            float wy = (y - origin[1]) * scale[1];
                            float wz = (heightAt(heights, quads, x, y) - origin[2]) * (scale[2] / 256f);
                            float ex = wx + nx;
                            float ey = wy + ny;
                            float ez = wz + nz;
                            TerrainSunShadow.DualHit hit = shadow.classify(
                                    ex - direction[0] * rayLength,
                                    ey - direction[1] * rayLength,
                                    ez - direction[2] * rayLength,
                                    ex, ey, ez);
                            if (hit.strict != null) {
                                strictByte = 0;
                            }
                            if (hit.loose != null) {
                                looseByte = 0;
                            }
                        }
                        loosePlanes[slot][index] = (byte) looseByte;
                        if (strictByte != (stored[storedSlot][index] & 0xFF)) {
                            mismatches[slot]++;
                        }
                        if (strictByte != looseByte) {
                            flips[slot]++;
                        }
                    }
                }
                System.err.println("shadow-threshold slot " + slot + " hours " + hours
                        + " flips " + flips[slot] + " strictMismatches " + mismatches[slot]);
            }

            for (int[] cell : probeCells) {
                int index = cell[1] * vertices + cell[0];
                List<Integer> strictRow = new ArrayList<>();
                List<Integer> looseRow = new ArrayList<>();
                for (int slot = 0; slot < slots; slot++) {
                    float hours = 24f * (slot + 0.5f) / slots;
                    int storedSlot = 0;
                    float hourDistance = Float.MAX_VALUE;
                    for (int candidate = 0; candidate < slots; candidate++) {
                        float distance = Math.abs(storedHours[candidate] - hours);
                        if (distance < hourDistance) {
                            hourDistance = distance;
                            storedSlot = candidate;
                        }
                    }
                    strictRow.add(stored[storedSlot][index] & 0xFF);
                    looseRow.add(loosePlanes[slot][index] & 0xFF);
                }
                Map<String, Object> probe = new LinkedHashMap<>();
                probe.put("gx", cell[0]);
                probe.put("gy", cell[1]);
                probe.put("current", strictRow);
                probe.put("trial", looseRow);
                probes.add(probe);
            }

            if (trialFile.getParentFile() != null) {
                Files.createDirectories(trialFile.getParentFile().toPath());
            }
            ByteBuffer out = ByteBuffer.allocate(16 + slots * (4 + gridPlane * 2)).order(ByteOrder.LITTLE_ENDIAN);
            out.put((byte) 'L').put((byte) '2').put((byte) 'I').put((byte) 'G');
            out.putInt(2);
            out.putInt(vertices);
            out.putInt(slots);
            for (int slot = 0; slot < slots; slot++) {
                out.putFloat(24f * (slot + 0.5f) / slots);
                out.put(loosePlanes[slot]);
                for (int i = 0; i < gridPlane; i++) {
                    out.put((byte) 255);
                }
            }
            Files.write(trialFile.toPath(), out.array());

            int mismatchTotal = 0;
            int flipTotal = 0;
            List<Integer> flipList = new ArrayList<>();
            List<Integer> mismatchList = new ArrayList<>();
            for (int slot = 0; slot < slots; slot++) {
                flipList.add(flips[slot]);
                mismatchList.add(mismatches[slot]);
                flipTotal += flips[slot];
                mismatchTotal += mismatches[slot];
            }
            return Json.object(
                    "ok", true,
                    "command", "shadow-threshold",
                    "strictUpper", 0.999f,
                    "looseUpper", 1f,
                    "strictMismatches", mismatchTotal,
                    "strictMismatchesBySlot", mismatchList,
                    "flips", flipTotal,
                    "flipsBySlot", flipList,
                    "probes", probes,
                    "trial", trialFile.getAbsolutePath());
        }
    }

    static String shadowMisses(File mapFile, File systemDir, File normalsFile, File casesFile) throws Exception {
        List<String> lines = Files.readAllLines(casesFile.toPath());
        UnrealSerializerFactory factory = createFactory(systemDir);
        try (UnrealPackage up = new UnrealPackage(mapFile, true)) {
            UnrealPackage.ExportEntry entry = select(up, "TerrainInfo0").stream()
                    .filter(item -> "TerrainInfo".equalsIgnoreCase(shortClass(safeClass(item))))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("TerrainInfo0 not found"));
            acmi.l2.clientmod.unreal.core.Object terrain = factory.getOrCreateObject(entry);
            L2Property scaleProperty = property(terrain, "TerrainScale");
            L2Property mapProperty = property(terrain, "TerrainMap");
            if (scaleProperty == null || mapProperty == null) {
                throw new IllegalArgumentException("TerrainInfo is missing TerrainScale or TerrainMap");
            }
            float[] scale = readScale(scaleProperty);
            float[] origin = TerrainSunShadow.readOrigin(EffectDecompiler.readTaggedProperties(up, entry));
            UnrealPackage.Entry<?> mapReference = up.objectReference(((Number) mapProperty.getAt(0)).intValue());
            Texture heightTexture = (Texture) factory.getOrCreateObject(mapReference);
            byte[] mip = heightTexture.mipMaps[0].data;
            int quads = (int) Math.round(Math.sqrt(mip.length / 2.0));
            int[] heights = new int[quads * quads];
            ByteBuffer heightBuffer = ByteBuffer.wrap(mip).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < heights.length; i++) {
                heights[i] = Short.toUnsignedInt(heightBuffer.getShort());
            }
            ByteBuffer normalFile = ByteBuffer.wrap(Files.readAllBytes(normalsFile.toPath())).order(ByteOrder.LITTLE_ENDIAN);
            if (normalFile.remaining() < 16
                    || normalFile.get() != (byte) 'L'
                    || normalFile.get() != (byte) '2'
                    || normalFile.get() != (byte) 'N'
                    || normalFile.get() != (byte) 'M') {
                throw new IllegalArgumentException("normals file is not L2NM");
            }
            int normalVersion = normalFile.getInt();
            int vertices = normalFile.getInt();
            normalFile.getInt();
            if (normalVersion != 1 || vertices != quads + 1) {
                throw new IllegalArgumentException("normals header does not match the height map");
            }
            float[] normalValues = new float[vertices * vertices * 3];
            for (int i = 0; i < normalValues.length; i++) {
                normalValues[i] = normalFile.getFloat();
            }
            TerrainSunShadow shadow = TerrainSunShadow.load(up, factory);
            float rayLength = TerrainSunShadow.RAY_LENGTH;
            List<Map<String, Object>> rows = new ArrayList<>();
            for (String line : lines) {
                String text = line.trim();
                if (text.isEmpty() || text.startsWith("#")) {
                    continue;
                }
                String[] parts = text.split(",");
                int x = Integer.parseInt(parts[0].trim());
                int y = Integer.parseInt(parts[1].trim());
                float hours = Float.parseFloat(parts[2].trim());
                int clientByte = Integer.parseInt(parts[3].trim());
                int trialByte = parts.length > 4 ? Integer.parseInt(parts[4].trim()) : -1;
                int normalIndex = (y * vertices + x) * 3;
                float nx = normalValues[normalIndex];
                float ny = normalValues[normalIndex + 1];
                float nz = normalValues[normalIndex + 2];
                float[] direction = safeDirection(hours, Float.intBitsToFloat(0x43340000), Float.intBitsToFloat(0x41F00000));
                float wx = (x - origin[0]) * scale[0];
                float wy = (y - origin[1]) * scale[1];
                int heightWord = heightAt(heights, quads, x, y);
                float wz = (heightWord - origin[2]) * (scale[2] / 256f);
                float ex = wx + nx;
                float ey = wy + ny;
                float ez = wz + nz;
                float sx = ex - direction[0] * rayLength;
                float sy = ey - direction[1] * rayLength;
                float sz = ez - direction[2] * rayLength;
                int open = intensityByte(direction, nx, ny, nz);
                TerrainSunShadow.Probe probe = shadow.probe(sx, sy, sz, ex, ey, ez);
                String group = "no-intersection";
                if (probe.accepted != null) {
                    group = "accepted";
                } else if (probe.nearestPastEnd != null && probe.nearestPastEnd.gapUu < 80f) {
                    group = "rejected-condition";
                } else if (probe.nearestOnSegment != null && probe.nearestOnSegment.outside < 0.02f) {
                    group = "rejected-condition";
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("gx", x);
                row.put("gy", y);
                row.put("rayHours", hours);
                row.put("clientByte", clientByte);
                row.put("trialByte", trialByte);
                row.put("openByte", open);
                row.put("group", group);
                row.put("surface", List.of(wx, wy, wz));
                row.put("vertexNormal", List.of(nx, ny, nz));
                row.put("direction", List.of(direction[0], direction[1], direction[2]));
                row.put("start", List.of(sx, sy, sz));
                row.put("end", List.of(ex, ey, ez));
                row.put("nearestMeshUu", probe.nearestMeshUu);
                row.put("nearestTriangleUu", probe.nearestTriangleUu);
                row.put("nearestMesh", probe.nearestMesh);
                row.put("nearestActor", probe.nearestActor);
                putNear(row, "accepted", probe.accepted);
                putNear(row, "onSegment", probe.nearestOnSegment);
                putNear(row, "pastEnd", probe.nearestPastEnd);
                rows.add(row);
            }
            return Json.object("ok", true, "command", "shadow-misses", "rows", rows);
        }
    }

    private static void putNear(Map<String, Object> row, String name, TerrainSunShadow.NearHit hit) {
        if (hit == null) {
            row.put(name, null);
            return;
        }
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("reason", hit.reason);
        value.put("u", hit.u);
        value.put("v", hit.v);
        value.put("w", hit.w);
        value.put("outside", hit.outside);
        value.put("gapUu", hit.gapUu);
        value.put("globalTriangle", hit.triangle);
        if (hit.ref != null) {
            value.put("actor", hit.ref.actor);
            value.put("mesh", hit.ref.mesh);
            value.put("localTriangle", hit.ref.localTriangle);
        }
        row.put(name, value);
    }

    static String shadowCases(File mapFile, File systemDir, File normalsFile, File casesFile) throws Exception {
        List<String> lines = Files.readAllLines(casesFile.toPath());
        UnrealSerializerFactory factory = createFactory(systemDir);
        try (UnrealPackage up = new UnrealPackage(mapFile, true)) {
            UnrealPackage.ExportEntry entry = select(up, "TerrainInfo0").stream()
                    .filter(item -> "TerrainInfo".equalsIgnoreCase(shortClass(safeClass(item))))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("TerrainInfo0 not found"));
            acmi.l2.clientmod.unreal.core.Object terrain = factory.getOrCreateObject(entry);
            L2Property scaleProperty = property(terrain, "TerrainScale");
            L2Property mapProperty = property(terrain, "TerrainMap");
            if (scaleProperty == null || mapProperty == null) {
                throw new IllegalArgumentException("TerrainInfo is missing TerrainScale or TerrainMap");
            }
            float[] scale = readScale(scaleProperty);
            float[] origin = TerrainSunShadow.readOrigin(EffectDecompiler.readTaggedProperties(up, entry));
            UnrealPackage.Entry<?> mapReference = up.objectReference(((Number) mapProperty.getAt(0)).intValue());
            Texture heightTexture = (Texture) factory.getOrCreateObject(mapReference);
            byte[] mip = heightTexture.mipMaps[0].data;
            int quads = (int) Math.round(Math.sqrt(mip.length / 2.0));
            int[] heights = new int[quads * quads];
            ByteBuffer heightBuffer = ByteBuffer.wrap(mip).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < heights.length; i++) {
                heights[i] = Short.toUnsignedInt(heightBuffer.getShort());
            }
            ByteBuffer normalFile = ByteBuffer.wrap(Files.readAllBytes(normalsFile.toPath())).order(ByteOrder.LITTLE_ENDIAN);
            if (normalFile.remaining() < 16
                    || normalFile.get() != (byte) 'L'
                    || normalFile.get() != (byte) '2'
                    || normalFile.get() != (byte) 'N'
                    || normalFile.get() != (byte) 'M') {
                throw new IllegalArgumentException("normals file is not L2NM");
            }
            int normalVersion = normalFile.getInt();
            int vertices = normalFile.getInt();
            normalFile.getInt();
            if (normalVersion != 1 || vertices != quads + 1) {
                throw new IllegalArgumentException("normals header does not match the height map");
            }
            float[] normalValues = new float[vertices * vertices * 3];
            for (int i = 0; i < normalValues.length; i++) {
                normalValues[i] = normalFile.getFloat();
            }
            TerrainSunShadow shadow = TerrainSunShadow.load(up, factory);
            float rayLength = TerrainSunShadow.RAY_LENGTH;
            List<Map<String, Object>> rows = new ArrayList<>();
            for (String line : lines) {
                String text = line.trim();
                if (text.isEmpty() || text.startsWith("#")) {
                    continue;
                }
                String[] parts = text.split(",");
                int x = Integer.parseInt(parts[0].trim());
                int y = Integer.parseInt(parts[1].trim());
                float hours = Float.parseFloat(parts[2].trim());
                int clientByte = Integer.parseInt(parts[3].trim());
                String kind = parts.length > 4 ? parts[4].trim() : "";
                int normalIndex = (y * vertices + x) * 3;
                float nx = normalValues[normalIndex];
                float ny = normalValues[normalIndex + 1];
                float nz = normalValues[normalIndex + 2];
                float[] direction = safeDirection(hours, Float.intBitsToFloat(0x43340000), Float.intBitsToFloat(0x41F00000));
                float wx = (x - origin[0]) * scale[0];
                float wy = (y - origin[1]) * scale[1];
                int heightWord = heightAt(heights, quads, x, y);
                float wz = (heightWord - origin[2]) * (scale[2] / 256f);
                float ex = wx + nx;
                float ey = wy + ny;
                float ez = wz + nz;
                float sx = ex - direction[0] * rayLength;
                float sy = ey - direction[1] * rayLength;
                float sz = ez - direction[2] * rayLength;
                TerrainSunShadow.DualHit hit = shadow.classify(sx, sy, sz, ex, ey, ez);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("kind", kind);
                row.put("gx", x);
                row.put("gy", y);
                row.put("rayHours", hours);
                row.put("clientByte", clientByte);
                row.put("surface", List.of(wx, wy, wz));
                row.put("heightWord", heightWord);
                row.put("vertexNormal", List.of(nx, ny, nz));
                row.put("direction", List.of(direction[0], direction[1], direction[2]));
                row.put("openByte", intensityByte(direction, nx, ny, nz));
                row.put("strictAccepted", hit.strict != null);
                if (hit.loose == null) {
                    row.put("rejectedHit", false);
                    rows.add(row);
                    continue;
                }
                TerrainSunShadow.RayHit loose = hit.loose;
                float hx = sx + (ex - sx) * loose.w;
                float hy = sy + (ey - sy) * loose.w;
                float hz = sz + (ez - sz) * loose.w;
                float[] a = shadow.corner(loose.triangle, 0);
                float[] b = shadow.corner(loose.triangle, 1);
                float[] c = shadow.corner(loose.triangle, 2);
                float e1x = b[0] - a[0];
                float e1y = b[1] - a[1];
                float e1z = b[2] - a[2];
                float e2x = c[0] - a[0];
                float e2y = c[1] - a[1];
                float e2z = c[2] - a[2];
                float fnx = e1y * e2z - e1z * e2y;
                float fny = e1z * e2x - e1x * e2z;
                float fnz = e1x * e2y - e1y * e2x;
                double faceLength = Math.sqrt(fnx * fnx + fny * fny + fnz * fnz);
                float unx = faceLength > 0 ? (float) (fnx / faceLength) : 0f;
                float uny = faceLength > 0 ? (float) (fny / faceLength) : 0f;
                float unz = faceLength > 0 ? (float) (fnz / faceLength) : 0f;
                float rdx = ex - sx;
                float rdy = ey - sy;
                float rdz = ez - sz;
                double rayNorm = Math.sqrt(rdx * rdx + rdy * rdy + rdz * rdz);
                double facing = rayNorm > 0 ? (rdx * unx + rdy * uny + rdz * unz) / rayNorm : 0;
                float dx = hx - wx;
                float dy = hy - wy;
                float dz = hz - wz;
                row.put("rejectedHit", hit.strict == null);
                row.put("w", loose.w);
                row.put("u", loose.u);
                row.put("v", loose.v);
                row.put("hit", List.of(hx, hy, hz));
                row.put("distanceUu", Math.sqrt(dx * dx + dy * dy + dz * dz));
                row.put("horizontalUu", Math.sqrt(dx * dx + dy * dy));
                row.put("verticalUu", dz);
                row.put("triangleNormal", List.of(unx, uny, unz));
                row.put("facingDot", facing);
                row.put("side", facing < 0 ? "front" : "back");
                row.put("triangleArea", 0.5 * faceLength);
                if (loose.ref != null) {
                    row.put("actor", loose.ref.actor);
                    row.put("actorIndex", loose.ref.actorIndex);
                    row.put("mesh", loose.ref.mesh);
                    row.put("localTriangle", loose.ref.localTriangle);
                }
                row.put("globalTriangle", loose.triangle);
                row.put("corners", List.of(
                        List.of(a[0], a[1], a[2]),
                        List.of(b[0], b[1], b[2]),
                        List.of(c[0], c[1], c[2])));
                rows.add(row);
            }
            return Json.object("ok", true, "command", "shadow-cases", "rows", rows);
        }
    }

    static String shadowRays(File mapFile, File systemDir, File normalsFile, String pointsText) throws Exception {
        String[] parts = pointsText.split(",");
        if (parts.length < 2 || (parts.length % 2) != 0) {
            throw new IllegalArgumentException("--points needs gx,gy pairs");
        }
        int pairCount = parts.length / 2;
        int[] gx = new int[pairCount];
        int[] gy = new int[pairCount];
        for (int i = 0; i < pairCount; i++) {
            gx[i] = Integer.parseInt(parts[i * 2].trim());
            gy[i] = Integer.parseInt(parts[i * 2 + 1].trim());
        }

        UnrealSerializerFactory factory = createFactory(systemDir);
        try (UnrealPackage up = new UnrealPackage(mapFile, true)) {
            UnrealPackage.ExportEntry entry = select(up, "TerrainInfo0").stream()
                    .filter(item -> "TerrainInfo".equalsIgnoreCase(shortClass(safeClass(item))))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("TerrainInfo0 not found"));
            acmi.l2.clientmod.unreal.core.Object terrain = factory.getOrCreateObject(entry);
            L2Property scaleProperty = property(terrain, "TerrainScale");
            L2Property mapProperty = property(terrain, "TerrainMap");
            if (scaleProperty == null || mapProperty == null) {
                throw new IllegalArgumentException("TerrainInfo is missing TerrainScale or TerrainMap");
            }
            float[] scale = readScale(scaleProperty);
            float[] origin = TerrainSunShadow.readOrigin(EffectDecompiler.readTaggedProperties(up, entry));
            UnrealPackage.Entry<?> mapReference = up.objectReference(((Number) mapProperty.getAt(0)).intValue());
            Texture heightTexture = (Texture) factory.getOrCreateObject(mapReference);
            byte[] mip = heightTexture.mipMaps[0].data;
            int quads = (int) Math.round(Math.sqrt(mip.length / 2.0));
            int[] heights = new int[quads * quads];
            ByteBuffer heightBuffer = ByteBuffer.wrap(mip).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < heights.length; i++) {
                heights[i] = Short.toUnsignedInt(heightBuffer.getShort());
            }

            ByteBuffer normals = ByteBuffer.wrap(Files.readAllBytes(normalsFile.toPath())).order(ByteOrder.LITTLE_ENDIAN);
            if (normals.remaining() < 16
                    || normals.get() != (byte) 'L'
                    || normals.get() != (byte) '2'
                    || normals.get() != (byte) 'N'
                    || normals.get() != (byte) 'M') {
                throw new IllegalArgumentException("normals file is not L2NM");
            }
            int normalVersion = normals.getInt();
            int vertices = normals.getInt();
            normals.getInt();
            if (normalVersion != 1 || vertices != quads + 1) {
                throw new IllegalArgumentException("normals header does not match the height map");
            }

            TerrainSunShadow shadow = TerrainSunShadow.load(up, factory);
            float hours = 1.5f;
            float[] direction = safeDirection(hours, Float.intBitsToFloat(0x43340000), Float.intBitsToFloat(0x41F00000));
            float rayLength = TerrainSunShadow.RAY_LENGTH;
            List<Map<String, Object>> rows = new ArrayList<>();
            float[][] rayStart = new float[pairCount][3];
            float[][] rayEnd = new float[pairCount][3];
            TerrainSunShadow.RayHit[] found = new TerrainSunShadow.RayHit[pairCount];
            for (int i = 0; i < pairCount; i++) {
                int x = gx[i];
                int y = gy[i];
                normals.position(16 + ((y * vertices + x) * 3) * 4);
                float nx = normals.getFloat();
                float ny = normals.getFloat();
                float nz = normals.getFloat();
                float wx = (x - origin[0]) * scale[0];
                float wy = (y - origin[1]) * scale[1];
                int heightWord = heightAt(heights, quads, x, y);
                float wz = (heightWord - origin[2]) * (scale[2] / 256f);
                float ex = wx + nx;
                float ey = wy + ny;
                float ez = wz + nz;
                float sx = ex - direction[0] * rayLength;
                float sy = ey - direction[1] * rayLength;
                float sz = ez - direction[2] * rayLength;
                rayStart[i][0] = sx;
                rayStart[i][1] = sy;
                rayStart[i][2] = sz;
                rayEnd[i][0] = ex;
                rayEnd[i][1] = ey;
                rayEnd[i][2] = ez;
                TerrainSunShadow.RayHit hit = shadow.firstHit(sx, sy, sz, ex, ey, ez);
                found[i] = hit;

                Map<String, Object> row = new LinkedHashMap<>();
                row.put("gx", x);
                row.put("gy", y);
                row.put("hours", hours);
                row.put("surface", List.of(wx, wy, wz));
                row.put("heightWord", heightWord);
                row.put("normal", List.of(nx, ny, nz));
                row.put("surfaceOffset", List.of(nx, ny, nz));
                row.put("surfaceOffsetLength", Math.sqrt(nx * nx + ny * ny + nz * nz));
                row.put("direction", List.of(direction[0], direction[1], direction[2]));
                row.put("rayLength", rayLength);
                row.put("segmentLength", Math.sqrt((ex - sx) * (ex - sx) + (ey - sy) * (ey - sy) + (ez - sz) * (ez - sz)));
                row.put("start", List.of(sx, sy, sz));
                row.put("end", List.of(ex, ey, ez));
                row.put("openByte", intensityByte(direction, nx, ny, nz));
                if (hit == null) {
                    row.put("hit", false);
                } else {
                    row.put("hit", true);
                    row.put("u", hit.u);
                    row.put("v", hit.v);
                    row.put("w", hit.w);
                    row.put("hitPoint", List.of(sx + (ex - sx) * hit.w, sy + (ey - sy) * hit.w, sz + (ez - sz) * hit.w));
                    row.put("globalTriangle", hit.triangle);
                    if (hit.ref != null) {
                        row.put("actor", hit.ref.actor);
                        row.put("actorIndex", hit.ref.actorIndex);
                        row.put("mesh", hit.ref.mesh);
                        row.put("localTriangle", hit.ref.localTriangle);
                    }
                    List<List<Float>> corners = new ArrayList<>();
                    for (int corner = 0; corner < 3; corner++) {
                        float[] point = shadow.corner(hit.triangle, corner);
                        corners.add(List.of(point[0], point[1], point[2]));
                    }
                    row.put("triangle", corners);
                }
                rows.add(row);
            }

            for (int i = 0; i < pairCount; i++) {
                if (found[i] != null) {
                    continue;
                }
                for (int j = 0; j < pairCount; j++) {
                    if (found[j] == null || found[j].ref == null) {
                        continue;
                    }
                    int actorIndex = found[j].ref.actorIndex;
                    float bestOutside = Float.MAX_VALUE;
                    int bestTriangle = -1;
                    float bestU = 0f;
                    float bestV = 0f;
                    float bestW = 0f;
                    for (int triangle = 0; triangle < shadow.triangleCount; triangle++) {
                        TerrainSunShadow.TriangleRef owner = shadow.owners[triangle];
                        if (owner == null || owner.actorIndex != actorIndex) {
                            continue;
                        }
                        float[] coeff = shadow.coefficients(
                                triangle,
                                rayStart[i][0], rayStart[i][1], rayStart[i][2],
                                rayEnd[i][0], rayEnd[i][1], rayEnd[i][2]);
                        if (coeff == null) {
                            continue;
                        }
                        float outside = outsideAmount(coeff[0], coeff[1], coeff[2]);
                        if (outside < bestOutside) {
                            bestOutside = outside;
                            bestTriangle = triangle;
                            bestU = coeff[0];
                            bestV = coeff[1];
                            bestW = coeff[2];
                        }
                    }
                    if (bestTriangle >= 0) {
                        TerrainSunShadow.TriangleRef owner = shadow.owners[bestTriangle];
                        Map<String, Object> closest = new LinkedHashMap<>();
                        closest.put("actor", owner.actor);
                        closest.put("mesh", owner.mesh);
                        closest.put("globalTriangle", bestTriangle);
                        closest.put("localTriangle", owner.localTriangle);
                        closest.put("u", bestU);
                        closest.put("v", bestV);
                        closest.put("w", bestW);
                        closest.put("outside", bestOutside);
                        closest.put("reject", rejectGate(bestU, bestV, bestW));
                        List<List<Float>> corners = new ArrayList<>();
                        for (int corner = 0; corner < 3; corner++) {
                            float[] point = shadow.corner(bestTriangle, corner);
                            corners.add(List.of(point[0], point[1], point[2]));
                        }
                        closest.put("triangle", corners);
                        rows.get(i).put("closestSameActor", closest);
                    }
                }
            }

            for (int i = 0; i < pairCount; i++) {
                if (found[i] == null) {
                    continue;
                }
                List<Map<String, Object>> others = new ArrayList<>();
                for (int j = 0; j < pairCount; j++) {
                    if (i == j) {
                        continue;
                    }
                    float[] coeff = shadow.coefficients(
                            found[i].triangle,
                            rayStart[j][0], rayStart[j][1], rayStart[j][2],
                            rayEnd[j][0], rayEnd[j][1], rayEnd[j][2]);
                    Map<String, Object> other = new LinkedHashMap<>();
                    other.put("gx", gx[j]);
                    other.put("gy", gy[j]);
                    if (coeff == null) {
                        other.put("parallel", true);
                    } else {
                        other.put("u", coeff[0]);
                        other.put("v", coeff[1]);
                        other.put("w", coeff[2]);
                        other.put("reject", rejectGate(coeff[0], coeff[1], coeff[2]));
                    }
                    others.add(other);
                }
                rows.get(i).put("sameTriangleOnOtherRays", others);
            }

            return Json.object(
                    "ok", true,
                    "command", "shadow-rays",
                    "triangles", shadow.triangleCount,
                    "owners", shadow.owners.length,
                    "rays", rows);
        }
    }

    private static float outsideAmount(float u, float v, float w) {
        float outside = 0f;
        if (u < 0f) {
            outside = Math.max(outside, -u);
        } else if (u > 1f) {
            outside = Math.max(outside, u - 1f);
        }
        if (v < 0f) {
            outside = Math.max(outside, -v);
        }
        if (u + v > 1f) {
            outside = Math.max(outside, u + v - 1f);
        }
        if (w <= 0.001f) {
            outside = Math.max(outside, 0.001f - w);
        } else if (w >= 0.999f) {
            outside = Math.max(outside, w - 0.999f);
        }
        return outside;
    }

    private static String rejectGate(float u, float v, float w) {
        if (u < 0f || u > 1f) {
            return "u";
        }
        if (v < 0f || u + v > 1f) {
            return "v";
        }
        if (!(w > 0.001f && w < 0.999f)) {
            return "w";
        }
        return "hit";
    }

    /**
     * EMERGENCY ONLY. Fan rebake. The in-game shadow is too far from the mesh:
     * about half a meter clear of a tree, while the stored mask covers the
     * trunk. Do not replace ExtractStoredIntensity with this file.
     */
    private static void writeFanGrid(
            File gridFile,
            SunFrame frame,
            File storedFile,
            int[] fanMean,
            int[] oneMean,
            int[] fanExact,
            int[] oneExact) throws Exception {
        if (gridFile.getParentFile() != null) {
            Files.createDirectories(gridFile.getParentFile().toPath());
        }
        final int slots = 8;
        final int fanMin = 16;
        final int fanMax = 96;
        final float varianceStop = 0.003f;
        final float spread = (float) Math.tan(Math.toRadians(0.266));
        final float azimuth = Float.intBitsToFloat(0x43340000);
        final float tilt = Float.intBitsToFloat(0x41F00000);
        float[][] disk = new float[fanMax][2];
        for (int i = 0; i < fanMax; i++) {
            float radius = (float) Math.sqrt(radicalInverse(i, 2));
            float angle = (float) (radicalInverse(i, 3) * Math.PI * 2.0);
            disk[i][0] = radius * (float) Math.cos(angle) * spread;
            disk[i][1] = radius * (float) Math.sin(angle) * spread;
        }
        byte[][] stored = storedFile == null ? null : readIntensity(storedFile, frame.vertices, slots);
        int plane = frame.vertices * frame.vertices;
        ByteBuffer out = ByteBuffer.allocate(16 + slots * (4 + plane * 2)).order(ByteOrder.LITTLE_ENDIAN);
        out.put((byte) 'L').put((byte) '2').put((byte) 'I').put((byte) 'G');
        out.putInt(2);
        out.putInt(frame.vertices);
        out.putInt(slots);
        long started = System.nanoTime();
        for (int slot = 0; slot < slots; slot++) {
            float hours = 24f * (slot + 0.5f) / slots;
            float[] direction = safeDirection(hours, azimuth, tilt);
            float[] tangent = new float[3];
            float[] bitangent = new float[3];
            sunBasis(direction, tangent, bitangent);
            out.putFloat(hours);
            long fanAbs = 0;
            long oneAbs = 0;
            int fanHit = 0;
            int oneHit = 0;
            int compared = 0;
            for (int i = 0; i < plane; i++) {
                int n = i * 3;
                int open = intensityByte(direction, frame.normals[n], frame.normals[n + 1], frame.normals[n + 2]);
                int fan = open;
                int single = open;
                if (open > 0 && frame.shadow.triangleCount > 0) {
                    int x = i % frame.vertices;
                    int y = i / frame.vertices;
                    float wx = (x - frame.origin[0]) * frame.scale[0];
                    float wy = (y - frame.origin[1]) * frame.scale[1];
                    float wz = (heightAt(frame.heights, frame.quads, x, y) - frame.origin[2]) * (frame.scale[2] / 256f);
                    float ex = wx + frame.normals[n];
                    float ey = wy + frame.normals[n + 1];
                    float ez = wz + frame.normals[n + 2];
                    if (frame.shadow.blocked(
                            ex - direction[0] * TerrainSunShadow.RAY_LENGTH,
                            ey - direction[1] * TerrainSunShadow.RAY_LENGTH,
                            ez - direction[2] * TerrainSunShadow.RAY_LENGTH,
                            ex, ey, ez)) {
                        single = 0;
                    }
                    int clear = 0;
                    int used = 0;
                    for (int ray = 0; ray < fanMax; ray++) {
                        float dx = direction[0] + tangent[0] * disk[ray][0] + bitangent[0] * disk[ray][1];
                        float dy = direction[1] + tangent[1] * disk[ray][0] + bitangent[1] * disk[ray][1];
                        float dz = direction[2] + tangent[2] * disk[ray][0] + bitangent[2] * disk[ray][1];
                        float length = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                        dx /= length;
                        dy /= length;
                        dz /= length;
                        used++;
                        if (!frame.shadow.blocked(
                                ex - dx * TerrainSunShadow.RAY_LENGTH,
                                ey - dy * TerrainSunShadow.RAY_LENGTH,
                                ez - dz * TerrainSunShadow.RAY_LENGTH,
                                ex, ey, ez)) {
                            clear++;
                        }
                        if (used >= fanMin) {
                            float fraction = clear / (float) used;
                            float variance = fraction * (1f - fraction) / used;
                            if (variance < varianceStop) {
                                break;
                            }
                        }
                    }
                    fan = (int) (open * (clear / (float) used));
                }
                out.put((byte) fan);
                if (stored != null) {
                    int previous = stored[slot][i] & 0xFF;
                    fanAbs += Math.abs(fan - previous);
                    oneAbs += Math.abs(single - previous);
                    if (fan == previous) {
                        fanHit++;
                    }
                    if (single == previous) {
                        oneHit++;
                    }
                    compared++;
                }
                if ((i + 1) % (frame.vertices * 16) == 0) {
                    System.err.println("slot " + slot + " row " + ((i + 1) / frame.vertices));
                }
            }
            for (int i = 0; i < plane; i++) {
                out.put((byte) 255);
            }
            if (compared > 0) {
                fanMean[slot] = (int) (fanAbs / compared);
                oneMean[slot] = (int) (oneAbs / compared);
                fanExact[slot] = fanHit;
                oneExact[slot] = oneHit;
            }
            System.err.println("slot " + slot + " done " + ((System.nanoTime() - started) / 1_000_000_000L) + "s");
        }
        Files.write(gridFile.toPath(), out.array());
    }

    private static float radicalInverse(int index, int base) {
        float value = 0f;
        float fraction = 1f / base;
        int n = index;
        while (n > 0) {
            value += (n % base) * fraction;
            n /= base;
            fraction /= base;
        }
        return value;
    }

    private static void sunBasis(float[] direction, float[] tangent, float[] bitangent) {
        float ax = Math.abs(direction[2]) < 0.9f ? 0f : 1f;
        float ay = 0f;
        float az = Math.abs(direction[2]) < 0.9f ? 1f : 0f;
        float cx = direction[1] * az - direction[2] * ay;
        float cy = direction[2] * ax - direction[0] * az;
        float cz = direction[0] * ay - direction[1] * ax;
        float inverse = 1f / (float) Math.sqrt(cx * cx + cy * cy + cz * cz);
        tangent[0] = cx * inverse;
        tangent[1] = cy * inverse;
        tangent[2] = cz * inverse;
        bitangent[0] = direction[1] * tangent[2] - direction[2] * tangent[1];
        bitangent[1] = direction[2] * tangent[0] - direction[0] * tangent[2];
        bitangent[2] = direction[0] * tangent[1] - direction[1] * tangent[0];
    }

    private static byte[][] readIntensity(File file, int vertices, int slots) throws Exception {
        ByteBuffer current = ByteBuffer.wrap(Files.readAllBytes(file.toPath())).order(ByteOrder.LITTLE_ENDIAN);
        if (current.remaining() < 16
                || current.get() != (byte) 'L'
                || current.get() != (byte) '2'
                || current.get() != (byte) 'I'
                || current.get() != (byte) 'G'
                || current.getInt() != 2
                || current.getInt() != vertices
                || current.getInt() != slots) {
            throw new IllegalArgumentException("stored grid is not an 8-slot L2IG of this terrain");
        }
        int plane = vertices * vertices;
        byte[][] value = new byte[slots][plane];
        for (int slot = 0; slot < slots; slot++) {
            current.getFloat();
            current.get(value[slot]);
            current.position(current.position() + plane);
        }
        return value;
    }

    private static final class SunFrame {
        final float[] normals;
        final int vertices;
        final int[] heights;
        final int quads;
        final float[] scale;
        final float[] origin;
        final TerrainSunShadow shadow;

        SunFrame(float[] normals, int vertices, int[] heights, int quads, float[] scale, float[] origin, TerrainSunShadow shadow) {
            this.normals = normals;
            this.vertices = vertices;
            this.heights = heights;
            this.quads = quads;
            this.scale = scale;
            this.origin = origin;
            this.shadow = shadow;
        }
    }

    /**
     * EMERGENCY ONLY. Raycasts eight sun slots. The grid to load in Unity is
     * the one from Output/ExtractStoredIntensity.java, not this file.
     */
    private static int[] writeIntensityGrid(
            File gridFile,
            float[] normals,
            int vertices,
            int[] heights,
            int quads,
            float[] scale,
            float[] origin,
            TerrainSunShadow shadow) throws Exception {
        if (gridFile.getParentFile() != null) {
            Files.createDirectories(gridFile.getParentFile().toPath());
        }
        final int slots = 8;
        final float azimuth = Float.intBitsToFloat(0x43340000);
        final float tilt = Float.intBitsToFloat(0x41F00000);
        int plane = vertices * vertices;
        ByteBuffer out = ByteBuffer.allocate(16 + slots * (4 + plane * 2)).order(ByteOrder.LITTLE_ENDIAN);
        out.put((byte) 'L').put((byte) '2').put((byte) 'I').put((byte) 'G');
        out.putInt(2);
        out.putInt(vertices);
        out.putInt(slots);
        int[] probe = new int[slots];
        for (int slot = 0; slot < slots; slot++) {
            float hours = 24f * (slot + 0.5f) / slots;
            float[] direction = safeDirection(hours, azimuth, tilt);
            out.putFloat(hours);
            for (int i = 0; i < plane; i++) {
                int n = i * 3;
                int value = intensityByte(direction, normals[n], normals[n + 1], normals[n + 2]);
                if (value > 0 && shadow.triangleCount > 0) {
                    int x = i % vertices;
                    int y = i / vertices;
                    float wx = (x - origin[0]) * scale[0];
                    float wy = (y - origin[1]) * scale[1];
                    float wz = (heightAt(heights, quads, x, y) - origin[2]) * (scale[2] / 256f);
                    float ex = wx + normals[n];
                    float ey = wy + normals[n + 1];
                    float ez = wz + normals[n + 2];
                    float sx = ex - direction[0] * TerrainSunShadow.RAY_LENGTH;
                    float sy = ey - direction[1] * TerrainSunShadow.RAY_LENGTH;
                    float sz = ez - direction[2] * TerrainSunShadow.RAY_LENGTH;
                    if (shadow.blocked(sx, sy, sz, ex, ey, ez)) {
                        value = 0;
                    }
                }
                out.put((byte) value);
                if (i == 64 * vertices + 64) {
                    probe[slot] = value;
                }
            }
            for (int i = 0; i < plane; i++) {
                out.put((byte) 255);
            }
        }
        Files.write(gridFile.toPath(), out.array());
        return probe;
    }

    private static float[] safeDirection(float hours, float azimuthDegrees, float tiltDegrees) {
        float azimuth = azimuthDegrees * Float.intBitsToFloat(0x3C8EFA35);
        float elevation = hours >= 6f && hours < 24f
                ? (hours - 6f) * Float.intBitsToFloat(0x3E32B8C3) - Float.intBitsToFloat(0x3FC90FDB)
                : hours * Float.intBitsToFloat(0x3F060A92) - Float.intBitsToFloat(0x3FC90FDB);
        float x = (float) (Math.sin(elevation) * Math.cos(azimuth));
        float y = (float) (Math.sin(elevation) * Math.sin(azimuth));
        float z = (float) Math.cos(elevation);
        float tilt = tiltDegrees * Float.intBitsToFloat(0x3C8EFA35);
        float rotatedY = y * (float) Math.cos(tilt) - z * (float) Math.sin(tilt);
        float rotatedZ = y * (float) Math.sin(tilt) + z * (float) Math.cos(tilt);
        x = -x;
        y = -rotatedY;
        z = -rotatedZ;
        if (z > 0f) {
            z = Float.intBitsToFloat(0x38D1B717);
        }
        float lengthSquared = x * x + y * y + z * z;
        if (lengthSquared < Float.intBitsToFloat(0x322BCC77)) {
            return new float[]{0f, 0f, -1f};
        }
        float inverse = 1f / (float) Math.sqrt(lengthSquared);
        return new float[]{x * inverse, y * inverse, z * inverse};
    }

    private static int intensityByte(float[] direction, float nx, float ny, float nz) {
        float q = direction[0] * nx + direction[1] * ny + direction[2] * nz;
        float sample = q < 0f ? q * -2f : 0f;
        int truncated = (int) (sample * 255f * 0.5f);
        if (truncated > 255) {
            return 255;
        }
        if (truncated < 0) {
            return 0;
        }
        return truncated;
    }

    private static int asInt(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof java.util.List<?> list && !list.isEmpty()) {
            return asInt(list.get(0));
        }
        if (value instanceof L2Property property) {
            return asInt(property.getAt(0));
        }
        throw new IllegalArgumentException("edge value: " + value);
    }

    private static L2Property property(acmi.l2.clientmod.unreal.core.Object object, String name) {
        for (L2Property property : object.properties) {
            if (name.equalsIgnoreCase(property.getName())) {
                return property;
            }
        }
        return null;
    }

    private static float[] readScale(L2Property property) {
        Object value = property.getAt(0);
        if (value instanceof java.util.List<?> fields) {
            float x = Float.NaN;
            float y = Float.NaN;
            float z = Float.NaN;
            for (Object field : fields) {
                if (!(field instanceof L2Property part)) {
                    continue;
                }
                float number = ((Number) part.getAt(0)).floatValue();
                if (part.getName().endsWith(".X") || part.getName().equals("X")) {
                    x = number;
                } else if (part.getName().endsWith(".Y") || part.getName().equals("Y")) {
                    y = number;
                } else if (part.getName().endsWith(".Z") || part.getName().equals("Z")) {
                    z = number;
                }
            }
            if (!Float.isNaN(x) && !Float.isNaN(y) && !Float.isNaN(z)) {
                return new float[]{x, y, z};
            }
        }
        throw new IllegalArgumentException("TerrainScale: " + value);
    }

    private static int heightAt(int[] heights, int quads, int x, int y) {
        if (x >= quads) {
            x = quads - 1;
        }
        if (y >= quads) {
            y = quads - 1;
        }
        return heights[y * quads + x];
    }

    private static boolean edgeBit(int[] edges, int quads, int x, int y) {
        int index = y * quads + x;
        int dword = index >> 5;
        if (dword < 0 || dword >= edges.length) {
            return false;
        }
        return (edges[dword] & (1 << (index & 31))) != 0;
    }

    private static float[] faceNormal(float[] positions, int vertices, int ax, int ay, int bx, int by, int cx, int cy) {
        int ia = (ay * vertices + ax) * 3;
        int ib = (by * vertices + bx) * 3;
        int ic = (cy * vertices + cx) * 3;
        float bax = positions[ib] - positions[ia];
        float bay = positions[ib + 1] - positions[ia + 1];
        float baz = positions[ib + 2] - positions[ia + 2];
        float cax = positions[ic] - positions[ia];
        float cay = positions[ic + 1] - positions[ia + 1];
        float caz = positions[ic + 2] - positions[ia + 2];
        return normalize(
                bay * caz - baz * cay,
                baz * cax - bax * caz,
                bax * cay - bay * cax
        );
    }

    private static void addFaces(float[] faces, int vertices, int x, int y, float[] sum) {
        int index = (y * vertices + x) * 6;
        sum[0] += faces[index] + faces[index + 3];
        sum[1] += faces[index + 1] + faces[index + 4];
        sum[2] += faces[index + 2] + faces[index + 5];
    }

    private static float[] normalize(float x, float y, float z) {
        float lengthSquared = x * x + y * y + z * z;
        if (lengthSquared < 1e-8f) {
            return new float[]{0f, 0f, 1f};
        }
        float inverse = 1f / (float) Math.sqrt(lengthSquared);
        return new float[]{x * inverse, y * inverse, z * inverse};
    }

    private static String sanitize(String name) {
        return name.replaceAll("[\\\\/:*?\"<>|]", "_");
    }
}
