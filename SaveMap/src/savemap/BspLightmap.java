package savemap;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.imageio.ImageIO;
import savemap.square.JsonText;
import savemap.unr.UnrBspWater;
import savemap.unr.UnrJson;
import savemap.unr.UnrZones;

/**
 * High Elf world BSP and its saved Beast lightmaps.
 *
 * Unlike BrushFloorMesh this reads the cut FBspNode geometry. A node owns the
 * iLightMap reference; an FLightMap owns the atlas placement and UV matrix.
 * Atlas bytes are decoded from the map, never regenerated.
 *
 * java -cp SaveMap/out savemap.BspLightmap map.unr outDir [minX minY minZ maxX maxY maxZ]
 */
public final class BspLightmap {
    private static final float UU = 52.5f;
    private static final float LIGHTMAP_EXTENT = 512f;
    private static final int PF_INVISIBLE = 0x00000001;
    private static final int PF_UNLIT = 0x00400000;

    private BspLightmap() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2 && args.length != 8) {
            throw new IllegalArgumentException(
                    "usage: BspLightmap <map.unr> <outDir> [minX minY minZ maxX maxY maxZ]");
        }
        float[] box = null;
        if (args.length == 8) {
            box = new float[6];
            for (int i = 0; i < 6; i++) {
                box[i] = Float.parseFloat(args[i + 2]);
            }
        }
        export(Path.of(args[0]), Path.of(args[1]), box);
    }

    public static void export(Path input, Path outDir, float[] box) throws Exception {
        export(input, outDir, box, null);
    }

    public static void export(Path input, Path outDir, float[] box, Path explicitClientRoot) throws Exception {
        byte[] source = Files.readAllBytes(input);
        PackageCrypt crypt = PackageCrypt.open(source, input.getFileName().toString());
        MapPackage map = PackageReader.read(crypt.decode(source), input.getFileName().toString());
        BspSurface.useMap(input, explicitClientRoot);
        MapExport export = worldModel(map);
        HouseInspect.ParsedObject props = HouseInspect.parseObject(map, export);
        Model model = readModel(export, props.propEnd, map.header.version);
        Files.createDirectories(outDir);
        Path clientRoot = explicitClientRoot != null
                ? explicitClientRoot
                : input.getParent() == null ? null : input.getParent().getParent();
        write(map, model, outDir, box, new UnrBspWater(clientRoot));
    }

    /** Export the saved BSP zone tree without inferring zones from Unity geometry. */
    public static void exportZones(Path input, Path outDir) throws Exception {
        byte[] source = Files.readAllBytes(input);
        PackageCrypt crypt = PackageCrypt.open(source, input.getFileName().toString());
        MapPackage map = PackageReader.read(crypt.decode(source), input.getFileName().toString());
        MapExport export = worldModel(map);
        HouseInspect.ParsedObject props = HouseInspect.parseObject(map, export);
        Model model = readModel(export, props.propEnd, map.header.version);
        UnrZones unrZones = new UnrZones(map);

        List<Map<String, Object>> zoneRows = new ArrayList<>();
        for (int slot = 0; slot < model.zoneActors.size(); slot++) {
            int ref = model.zoneActors.get(slot);
            UnrZones.Zone zone = unrZones.byRef(ref);
            if (zone != null) {
                zoneRows.add(unrZones.json(zone, slot));
            } else {
                Map<String, Object> unresolved = new LinkedHashMap<>();
                unresolved.put("slot", slot);
                unresolved.put("ref", ref);
                unresolved.put("unresolved", true);
                zoneRows.add(unresolved);
            }
        }
        List<Map<String, Object>> nodeRows = new ArrayList<>();
        for (Node node : model.nodes) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("plane", node.plane);
            row.put("back", node.iBack);
            row.put("front", node.iFront);
            row.put("zones", new int[] {node.zone0, node.zone1});
            nodeRows.add(row);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("kind", "zoneEnvironments");
        root.put("format", 1);
        root.put("uuPerMeter", UU);
        root.put("zones", zoneRows);
        root.put("nodes", nodeRows);
        Files.createDirectories(outDir);
        UnrJson.write(outDir.resolve("zone-environments.json"), root);
        System.out.printf(Locale.US, "Zone environments slots=%d nodes=%d file=%s%n",
                zoneRows.size(), nodeRows.size(), outDir.resolve("zone-environments.json"));
    }

    private static MapExport worldModel(MapPackage map) {
        MapExport best = null;
        int bestNodes = -1;
        int second = -1;
        for (MapExport export : map.exports) {
            if (!"Model".equals(HouseInspect.shortClass(export))) {
                continue;
            }
            HouseInspect.ParsedObject props = HouseInspect.parseObject(map, export);
            int nodes = nodeCount(export.body, props.propEnd);
            if (nodes > bestNodes) {
                second = bestNodes;
                bestNodes = nodes;
                best = export;
            } else if (nodes > second) {
                second = nodes;
            }
        }
        if (best == null || bestNodes <= 0) {
            throw new IllegalStateException("the map has no world BSP model");
        }
        if (second > bestNodes / 10) {
            System.out.println("warning: another model has " + second + " nodes; using " + bestNodes);
        }
        return best;
    }

    private static int nodeCount(byte[] body, int tail) {
        try {
            Bytes in = new Bytes(body);
            in.pos = tail + 41;
            int vectors = count(in, "vectors", 12);
            skip(in, vectors, 12, "vectors");
            int points = count(in, "points", 12);
            skip(in, points, 12, "points");
            return count(in, "nodes", 60);
        } catch (RuntimeException ex) {
            return 0;
        }
    }

    private static Model readModel(MapExport export, int tail, int version) {
        Model model = new Model();
        Bytes in = new Bytes(export.body);
        in.pos = tail;
        String step = "primitive";
        try {
            require(in.remaining() >= 41, "short primitive prefix");
            skip(in, 41);
            step = "vectors";
            int vectors = count(in, step, 12);
            for (int i = 0; i < vectors; i++) {
                model.vectors.add(vector(in));
            }
            step = "points";
            int points = count(in, step, 12);
            for (int i = 0; i < points; i++) {
                model.points.add(vector(in));
            }
            step = "nodes";
            int nodes = count(in, step, 60);
            for (int i = 0; i < nodes; i++) {
                model.nodes.add(readNode(in));
            }
            step = "surfs";
            int surfs = count(in, step, 20);
            for (int i = 0; i < surfs; i++) {
                model.surfs.add(readSurf(in));
            }
            step = "verts";
            int verts = count(in, step, 2);
            for (int i = 0; i < verts; i++) {
                model.verts.add(new Vert(in.compact(), in.compact()));
            }
            step = "shared";
            model.shared = in.i32();
            step = "zones";
            int zones = in.i32();
            require(zones >= 0 && zones <= 256, "zones=" + zones);
            for (int i = 0; i < zones; i++) {
                model.zoneActors.add(in.compact());
                skip(in, 20);
            }
            step = "polys";
            model.polys = in.compact();
            step = "boxes";
            int boxes = count(in, step, 25);
            skip(in, boxes, 25, step);
            step = "hulls";
            int hulls = count(in, step, 4);
            skip(in, hulls, 4, step);
            step = "spans";
            int spans = count(in, step, 11);
            for (int i = 0; i < spans; i++) {
                in.compact();
                in.compact();
                in.compact();
                skip(in, 8);
            }
            step = "links";
            int links = count(in, step, 1);
            for (int i = 0; i < links; i++) {
                in.compact();
            }
            step = "counts";
            model.count0 = in.i32();
            model.count1 = in.i32();
            step = "lightLeaves";
            int leaves = count(in, step, 18);
            for (int i = 0; i < leaves; i++) {
                int inner = count(in, step, 40);
                skip(in, inner, 40, step);
                skip(in, 4);
                in.compact();
                skip(in, 12);
            }
            model.lightLeaves = leaves;
            step = "lightmaps";
            int lightmaps = count(in, step, 100);
            for (int i = 0; i < lightmaps; i++) {
                model.lightmaps.add(readLightmap(in));
            }
            step = "atlases";
            int atlases = count(in, step, 3);
            for (int i = 0; i < atlases; i++) {
                model.atlases.add(readAtlas(in, export.serialOffset, version));
            }
            // Core.dll and CrumaTor gate the post-atlas metadata by package version.
            if (version >= 125) {
                step = "collision";
                int collision = count(in, step, 8);
                skip(in, collision, 8, step);
                model.collision = collision;
            }
            if (version >= 127) {
                step = "end";
                model.end = in.i32();
            }
            model.consumed = in.pos;
            model.bodySize = in.data.length;
            require(in.remaining() == 0, "unparsed tail bytes=" + in.remaining());
            return model;
        } catch (RuntimeException ex) {
            throw new IllegalStateException(export.objectText + " step=" + step + " at="
                    + in.pos + "/" + in.data.length + ": " + ex.getMessage(), ex);
        }
    }

    private static Node readNode(Bytes in) {
        Node node = new Node();
        node.plane = floats(in, 4);
        skip(in, 8);
        node.flags = in.u8();
        node.iVertPool = in.compact();
        node.iSurf = in.compact();
        node.iBack = in.compact();
        node.iFront = in.compact();
        node.iPlane = in.compact();
        node.iCollisionBound = in.compact();
        node.iRenderBound = in.compact();
        skip(in, 32);
        node.zone0 = in.u8();
        node.zone1 = in.u8();
        node.numVertices = in.u8();
        node.leaf0 = in.i32();
        node.leaf1 = in.i32();
        node.iSection = in.i32();
        node.iFirstVertex = in.i32();
        node.iLightMap = in.i32();
        return node;
    }

    private static Surf readSurf(Bytes in) {
        Surf surf = new Surf();
        surf.material = in.compact();
        surf.flags = in.i32();
        surf.pBase = in.compact();
        surf.vNormal = in.compact();
        surf.textureU = in.compact();
        surf.textureV = in.compact();
        surf.brushPoly = in.compact();
        surf.actor = in.compact();
        surf.plane = floats(in, 4);
        surf.lightMapScale = f32(in);
        surf.licenseTail = in.i32();
        return surf;
    }

    private static Lightmap readLightmap(Bytes in) {
        Lightmap light = new Lightmap();
        light.texture = in.compact();
        light.surface = in.compact();
        light.zone = in.compact();
        light.offsetX = in.compact();
        light.offsetY = in.compact();
        light.sizeX = in.compact();
        light.sizeY = in.compact();
        require(light.offsetX >= 0 && light.offsetY >= 0
                && light.sizeX >= 0 && light.sizeY >= 0
                && light.sizeX <= 4096 && light.sizeY <= 4096,
                "invalid lightmap placement");
        light.matrix = floats(in, 16);
        light.base = floats(in, 3);
        light.axisX = floats(in, 3);
        light.axisY = floats(in, 3);
        int entries = count(in, "lightEntries", 29);
        for (int i = 0; i < entries; i++) {
            Entry entry = new Entry();
            entry.light = in.compact();
            int bytes = count(in, "lightBitmap", 1);
            entry.bitmapBytes = bytes;
            skip(in, bytes);
            entry.sizeX = in.i32();
            entry.sizeY = in.i32();
            entry.stride = in.i32();
            entry.minX = in.i32();
            entry.minY = in.i32();
            entry.maxX = in.i32();
            entry.maxY = in.i32();
            light.entries.add(entry);
        }
        light.level = in.compact();
        light.trailer = in.i32();
        return light;
    }

    private static Atlas readAtlas(Bytes in, int serialOffset, int version) {
        Atlas atlas = new Atlas();
        int variants = count(in, "atlasVariants", 30);
        for (int i = 0; i < variants; i++) {
            Variant variant = new Variant();
            variant.level = in.compact();
            variant.lightmaps = intArray(in);
            variant.time = Integer.toUnsignedLong(in.i32())
                    | ((long) in.i32() << 32);
            variant.revision = in.i32();
            variant.fullEnd = in.i32();
            variant.full = lazyBytes(in);
            require(variant.fullEnd == serialOffset + in.pos,
                    "full lazy end stored=" + variant.fullEnd + " actual=" + (serialOffset + in.pos));
            variant.halfEnd = in.i32();
            variant.half = lazyBytes(in);
            require(variant.halfEnd == serialOffset + in.pos,
                    "half lazy end stored=" + variant.halfEnd + " actual=" + (serialOffset + in.pos));
            variant.format = in.u8();
            variant.width = in.i32();
            variant.height = in.i32();
            variant.staticRevision = in.i32();
            require(variant.width >= 0 && variant.height >= 0
                    && variant.width <= 16384 && variant.height <= 16384,
                    "atlas dimensions=" + variant.width + "x" + variant.height);
            atlas.variants.add(variant);
        }
        atlas.lightmaps = intArray(in);
        if (version > 125) {
            atlas.owner = in.compact();
        }
        return atlas;
    }

    private static int[] intArray(Bytes in) {
        int count = count(in, "intArray", 4);
        int[] values = new int[count];
        for (int i = 0; i < count; i++) {
            values[i] = in.i32();
        }
        return values;
    }

    private static byte[] lazyBytes(Bytes in) {
        int bytes = count(in, "lazyBytes", 1);
        return in.take(bytes);
    }

    private static void write(MapPackage map, Model model, Path outDir, float[] box,
            UnrBspWater water) throws Exception {
        StringBuilder floors = new StringBuilder();
        StringBuilder walls = new StringBuilder();
        StringBuilder report = new StringBuilder();
        writeHeader(floors, "floors");
        writeHeader(walls, "bspWalls");

        List<Face> floorFaces = faces(map, model, box, true, water);
        List<Face> wallFaces = faces(map, model, box, false, water);
        Set<String> usedAtlases = new LinkedHashSet<>();
        addUsedAtlases(usedAtlases, floorFaces);
        addUsedAtlases(usedAtlases, wallFaces);
        // Each saved atlas is a three-hour TimeEnv state. Keep every state for
        // the runtime selector; triangle.lightmapVariant remains the base slot.
        for (String key : new LinkedHashSet<>(usedAtlases)) {
            int atlasIndex = Integer.parseInt(key.split(":")[0]);
            Atlas atlas = model.atlases.get(atlasIndex);
            for (int v = 0; v < atlas.variants.size(); v++) {
                Variant variant = atlas.variants.get(v);
                if (variant.width > 0 && variant.height > 0 && variant.full.length > 0) {
                    usedAtlases.add(atlasIndex + ":" + v);
                }
            }
        }
        writeAtlasJson(floors, model, usedAtlases);
        writeAtlasJson(walls, model, usedAtlases);
        Map<UnrBspWater.Descriptor, Integer> floorWater = writeWaterMaterials(floors, floorFaces);
        Map<UnrBspWater.Descriptor, Integer> wallWater = writeWaterMaterials(walls, wallFaces);
        writeReport(report, map, model, floorFaces, usedAtlases);

        int floorTriangles = writeTriangles(floors, floorFaces, floorWater);
        int wallTriangles = writeTriangles(walls, wallFaces, wallWater);
        Files.writeString(outDir.resolve("floors.json"), floors.toString());
        Files.writeString(outDir.resolve("bsp-walls.json"), walls.toString());
        Files.writeString(outDir.resolve("bsp-lighting.json"), report.toString());
        writeNodeDiagnostics(map, model, outDir, box);

        Path textures = outDir.resolve("lightmaps");
        Files.createDirectories(textures);
        for (String key : usedAtlases) {
            String[] parts = key.split(":");
            int atlasIndex = Integer.parseInt(parts[0]);
            int variantIndex = Integer.parseInt(parts[1]);
            Variant variant = model.atlases.get(atlasIndex).variants.get(variantIndex);
            String name = "atlas_" + atlasIndex + "_" + variantIndex + ".png";
            ImageIO.write(decodeDxt1(variant), "png", textures.resolve(name).toFile());
        }
        System.out.printf(Locale.US,
                "BSP lighting nodes=%d surfs=%d lightmaps=%d atlases=%d selectedFloors=%d floorTris=%d selectedWalls=%d wallTris=%d waterMaterials=%d usedAtlases=%d consumed=%d/%d%n",
                model.nodes.size(), model.surfs.size(), model.lightmaps.size(), model.atlases.size(),
                floorFaces.size(), floorTriangles, wallFaces.size(), wallTriangles,
                floorWater.size() + wallWater.size(), usedAtlases.size(), model.consumed, model.bodySize);
    }

    private static void writeHeader(StringBuilder out, String kind) {
        out.append("{\n  \"kind\": \"").append(kind).append("\",\n");
        out.append("  \"source\": \"levelModel\",\n");
        out.append("  \"lighting\": \"savedBeastBsp\",\n");
        out.append("  \"lightScale\": 2.0,\n");
        out.append("  \"lightmapExtent\": 512,\n");
    }

    private static void addUsedAtlases(Set<String> used, List<Face> faces) {
        for (Face face : faces) {
            if (face.water == null && face.atlas >= 0) {
                used.add(face.atlas + ":" + face.variant);
            }
        }
    }

    private static Map<UnrBspWater.Descriptor, Integer> writeWaterMaterials(
            StringBuilder out, List<Face> faces) {
        Map<UnrBspWater.Descriptor, Integer> ids = new LinkedHashMap<>();
        for (Face face : faces) {
            if (face.water != null && !ids.containsKey(face.water)) {
                ids.put(face.water, ids.size());
            }
        }
        out.append("  \"waterMaterials\": [");
        for (Map.Entry<UnrBspWater.Descriptor, Integer> entry : ids.entrySet()) {
            if (entry.getValue() > 0) {
                out.append(',');
            }
            out.append("\n    ").append(entry.getKey().toJson());
        }
        out.append(ids.isEmpty() ? "],\n" : "\n  ],\n");
        return ids;
    }

    private static int writeTriangles(StringBuilder out, List<Face> faces,
            Map<UnrBspWater.Descriptor, Integer> waterIds) {
        out.append("  \"triangles\": [\n");
        int triangleCount = 0;
        for (Face face : faces) {
            int waterMaterial = face.water == null ? -1 : waterIds.get(face.water);
            for (int v = 1; v < face.world.length - 1; v++) {
                if (triangleCount++ > 0) {
                    out.append(",\n");
                }
                // (x,y,z) -> (y,z,x) is a cyclic permutation and preserves handedness.
                // Keep the UNR fan winding: reversing it flips MeshCollider contact normals.
                int[] order = {0, v, v + 1};
                out.append("    {\"texture\": \"").append(JsonText.quote(face.texture)).append("\", ");
                out.append("\"texturePackage\": \"").append(JsonText.quote(face.texturePackage)).append("\", ");
                out.append("\"node\": ").append(face.node).append(", ");
                out.append("\"surface\": ").append(face.surface).append(", ");
                out.append("\"waterMaterial\": ").append(waterMaterial).append(", ");
                out.append("\"lightmap\": ").append(face.lightmap).append(", ");
                out.append("\"lightmapTexture\": ").append(waterMaterial >= 0 ? -1 : face.atlas).append(", ");
                out.append("\"lightmapVariant\": ").append(waterMaterial >= 0 ? -1 : face.variant).append(", ");
                out.append("\"polyFlags\": ").append(face.flags & 0xffffffffL).append(", ");
                out.append("\"lightMapScale\": ").append(number(face.lightMapScale));
                String[] names = {"a", "b", "c"};
                for (int k = 0; k < 3; k++) {
                    int index = order[k];
                    float[] p = face.world[index];
                    out.append(", \"").append(names[k]).append("\": [");
                    out.append(number(p[1] / UU)).append(',').append(number(p[2] / UU)).append(',')
                            .append(number(p[0] / UU)).append(',')
                            .append(number(face.u[index] - face.centerU)).append(',')
                            .append(number(-(face.v[index] - face.centerV)));
                    if (face.atlas >= 0) {
                        out.append(',').append(number(face.lightU[index])).append(',')
                                .append(number(1f - face.lightV[index]));
                    } else {
                        out.append(",0,0");
                    }
                    out.append(']');
                }
                out.append('}');
            }
        }
        out.append("\n  ]\n}\n");
        return triangleCount;
    }

    private static List<Face> faces(MapPackage map, Model model, float[] box, boolean floor,
            UnrBspWater water) {
        List<Face> result = new ArrayList<>();
        for (int nodeIndex = 0; nodeIndex < model.nodes.size(); nodeIndex++) {
            Node node = model.nodes.get(nodeIndex);
            if (node.numVertices < 3 || node.numVertices > 64
                    || node.iSurf < 0 || node.iSurf >= model.surfs.size()) {
                continue;
            }
            Surf surf = model.surfs.get(node.iSurf);
            if ((surf.flags & PF_INVISIBLE) != 0) {
                continue;
            }
            float[][] world = new float[node.numVertices][];
            boolean inside = box == null;
            for (int v = 0; v < node.numVertices; v++) {
                int pool = node.iVertPool + v;
                if (pool < 0 || pool >= model.verts.size()) {
                    world = null;
                    break;
                }
                int point = model.verts.get(pool).point;
                if (point < 0 || point >= model.points.size()) {
                    world = null;
                    break;
                }
                world[v] = model.points.get(point);
                if (box != null && contains(box, world[v])) {
                    inside = true;
                }
            }
            if (world == null || !inside || isFloor(model, surf) != floor) {
                continue;
            }
            Face face = new Face();
            face.node = nodeIndex;
            face.surface = node.iSurf;
            face.flags = surf.flags;
            face.lightMapScale = surf.lightMapScale;
            face.world = world;
            BspSurface.TextureMapping mapping = BspSurface.textureMapping(map, surf.material);
            face.texture = mapping.name();
            face.texturePackage = mapping.packageName();
            face.water = water.forMaterial(map, surf.material);
            if (face.water != null) {
                face.texture = face.water.baseTexture;
                face.texturePackage = face.water.baseTexturePackage;
            }
            float[] origin = at(model.points, surf.pBase);
            float[] axisU = at(model.vectors, surf.textureU);
            float[] axisV = at(model.vectors, surf.textureV);
            face.u = new float[world.length];
            face.v = new float[world.length];
            float sumU = 0f;
            float sumV = 0f;
            for (int v = 0; v < world.length; v++) {
                face.u[v] = project(world[v], origin, axisU) / mapping.width();
                face.v[v] = project(world[v], origin, axisV) / mapping.height();
                sumU += face.u[v];
                sumV += face.v[v];
            }
            face.centerU = (float) Math.floor(sumU / world.length + 0.5);
            face.centerV = (float) Math.floor(sumV / world.length + 0.5);

            face.lightmap = (surf.flags & PF_UNLIT) == 0 ? node.iLightMap : -1;
            face.atlas = -1;
            face.variant = -1;
            if (face.lightmap >= 0 && face.lightmap < model.lightmaps.size()) {
                Lightmap light = model.lightmaps.get(face.lightmap);
                if (light.texture >= 0 && light.texture < model.atlases.size()) {
                    Atlas atlas = model.atlases.get(light.texture);
                    int variant = firstUsable(atlas);
                    if (variant >= 0) {
                        face.atlas = light.texture;
                        face.variant = variant;
                        face.lightU = new float[world.length];
                        face.lightV = new float[world.length];
                        for (int v = 0; v < world.length; v++) {
                            float[] p = world[v];
                            float[] m = light.matrix;
                            face.lightU[v] = (light.offsetX + m[0] * p[0] + m[4] * p[1]
                                    + m[8] * p[2] + m[12]) / LIGHTMAP_EXTENT;
                            face.lightV[v] = (light.offsetY + m[1] * p[0] + m[5] * p[1]
                                    + m[9] * p[2] + m[13]) / LIGHTMAP_EXTENT;
                        }
                    }
                }
            }
            result.add(face);
        }
        return result;
    }

    /** Diagnostic view: no geometry is discarded by the wall/floor split. */
    private static void writeNodeDiagnostics(MapPackage map, Model model, Path outDir, float[] box)
            throws Exception {
        StringBuilder out = new StringBuilder();
        out.append("{\n  \"kind\": \"bspNodeDiagnostics\",\n  \"nodes\": [\n");
        int written = 0;
        for (int nodeIndex = 0; nodeIndex < model.nodes.size(); nodeIndex++) {
            Node node = model.nodes.get(nodeIndex);
            if (node.numVertices < 3 || node.numVertices > 64
                    || node.iSurf < 0 || node.iSurf >= model.surfs.size()) {
                continue;
            }
            Surf surf = model.surfs.get(node.iSurf);
            float[][] world = new float[node.numVertices][];
            boolean inside = box == null;
            for (int v = 0; v < node.numVertices; v++) {
                int pool = node.iVertPool + v;
                if (pool < 0 || pool >= model.verts.size()) {
                    world = null;
                    break;
                }
                int point = model.verts.get(pool).point;
                if (point < 0 || point >= model.points.size()) {
                    world = null;
                    break;
                }
                world[v] = model.points.get(point);
                if (box != null && contains(box, world[v])) {
                    inside = true;
                }
            }
            if (world == null || !inside) {
                continue;
            }
            float[] normal = at(model.vectors, surf.vNormal);
            if (normal == null) {
                continue;
            }
            if (written++ > 0) {
                out.append(",\n");
            }
            out.append("    {\"node\": ").append(nodeIndex)
                    .append(", \"surface\": ").append(node.iSurf)
                    .append(", \"texture\": \"")
                    .append(JsonText.quote(BspSurface.textureMapping(map, surf.material).name()))
                    .append("\", \"nodeFlags\": ").append(node.flags)
                    .append(", \"polyFlags\": ").append(surf.flags & 0xffffffffL)
                    .append(", \"section\": ").append(node.iSection)
                    .append(", \"zones\": [").append(node.zone0).append(',').append(node.zone1).append(']')
                    .append(", \"lightmap\": ").append(node.iLightMap)
                    .append(", \"storedNormal\": [").append(number(normal[0])).append(',')
                    .append(number(normal[1])).append(',').append(number(normal[2])).append(']')
                    .append(", \"storedFloor\": ").append(isFloor(model, surf))
                    .append(", \"geometricFloor\": ").append(isGeometricFloor(world))
                    .append(", \"legacyWall\": ").append(isLegacyWall(world))
                    .append(", \"vertices\": [");
            for (int v = 0; v < world.length; v++) {
                if (v > 0) {
                    out.append(',');
                }
                float[] p = world[v];
                out.append('[').append(number(p[1] / UU)).append(',').append(number(p[2] / UU))
                        .append(',').append(number(p[0] / UU)).append(']');
            }
            out.append("]}");
        }
        out.append("\n  ]\n}\n");
        Files.writeString(outDir.resolve("bsp-node-diagnostics.json"), out.toString());
    }

    private static boolean isGeometricFloor(float[][] world) {
        float ax = world[1][0] - world[0][0];
        float ay = world[1][1] - world[0][1];
        float az = world[1][2] - world[0][2];
        float bx = world[2][0] - world[0][0];
        float by = world[2][1] - world[0][1];
        float bz = world[2][2] - world[0][2];
        float nx = ay * bz - az * by;
        float ny = az * bx - ax * bz;
        float nz = ax * by - ay * bx;
        float n2 = nx * nx + ny * ny + nz * nz;
        return n2 > 1.0e-8f && nz * nz >= 0.7225f * n2;
    }

    private static boolean isLegacyWall(float[][] world) {
        float ax = world[1][0] - world[0][0];
        float ay = world[1][1] - world[0][1];
        float az = world[1][2] - world[0][2];
        float bx = world[2][0] - world[0][0];
        float by = world[2][1] - world[0][1];
        float bz = world[2][2] - world[0][2];
        float nx = ay * bz - az * by;
        float ny = az * bx - ax * bz;
        float nz = ax * by - ay * bx;
        float n2 = nx * nx + ny * ny + nz * nz;
        return nz * nz < 0.7225f * n2;
    }

    private static int firstUsable(Atlas atlas) {
        for (int i = 0; i < atlas.variants.size(); i++) {
            Variant variant = atlas.variants.get(i);
            if (variant.width > 0 && variant.height > 0 && variant.full.length > 0) {
                return i;
            }
        }
        return -1;
    }

    private static void writeAtlasJson(StringBuilder out, Model model, Set<String> used) {
        out.append("  \"atlases\": [\n");
        int written = 0;
        for (int a = 0; a < model.atlases.size(); a++) {
            Atlas atlas = model.atlases.get(a);
            for (int v = 0; v < atlas.variants.size(); v++) {
                if (!used.contains(a + ":" + v)) {
                    continue;
                }
                Variant variant = atlas.variants.get(v);
                if (written++ > 0) {
                    out.append(",\n");
                }
                out.append("    {\"index\": ").append(a).append(", \"variant\": ").append(v)
                        .append(", \"file\": \"lightmaps/atlas_").append(a).append('_').append(v)
                        .append(".png\", \"width\": ").append(variant.width)
                        .append(", \"height\": ").append(variant.height)
                        .append(", \"format\": ").append(variant.format)
                        .append(", \"levelRef\": ").append(variant.level)
                        .append(", \"revision\": ").append(variant.revision)
                        .append(", \"staticRevision\": ").append(variant.staticRevision).append('}');
            }
        }
        out.append("\n  ],\n");
    }

    private static void writeReport(StringBuilder out, MapPackage map, Model model,
            List<Face> faces, Set<String> used) {
        out.append("{\n  \"format\": 1,\n");
        out.append("  \"packageVersion\": ").append(map.header.version).append(",\n");
        out.append("  \"licenseeVersion\": ").append(map.header.licensee).append(",\n");
        out.append("  \"model\": {\"vectors\": ").append(model.vectors.size())
                .append(", \"points\": ").append(model.points.size())
                .append(", \"nodes\": ").append(model.nodes.size())
                .append(", \"surfs\": ").append(model.surfs.size())
                .append(", \"verts\": ").append(model.verts.size())
                .append(", \"shared\": ").append(model.shared)
                .append(", \"polysRef\": ").append(model.polys)
                .append(", \"lightLeaves\": ").append(model.lightLeaves)
                .append(", \"collision\": ").append(model.collision)
                .append(", \"end\": ").append(model.end)
                .append(", \"consumed\": ").append(model.consumed)
                .append(", \"bodySize\": ").append(model.bodySize).append("},\n");
        int withLight = 0;
        int unlit = 0;
        for (Face face : faces) {
            if (face.atlas >= 0) {
                withLight++;
            }
            if ((face.flags & PF_UNLIT) != 0) {
                unlit++;
            }
        }
        out.append("  \"selectedFloors\": {\"nodes\": ").append(faces.size())
                .append(", \"withLightmap\": ").append(withLight)
                .append(", \"unlit\": ").append(unlit).append("},\n");
        out.append("  \"lightmaps\": [\n");
        for (int i = 0; i < model.lightmaps.size(); i++) {
            Lightmap light = model.lightmaps.get(i);
            if (i > 0) {
                out.append(",\n");
            }
            out.append("    {\"index\": ").append(i)
                    .append(", \"texture\": ").append(light.texture)
                    .append(", \"surface\": ").append(light.surface)
                    .append(", \"zone\": ").append(light.zone)
                    .append(", \"offset\": [").append(light.offsetX).append(',').append(light.offsetY).append(']')
                    .append(", \"size\": [").append(light.sizeX).append(',').append(light.sizeY).append(']')
                    .append(", \"matrix\": ").append(floatArray(light.matrix))
                    .append(", \"base\": ").append(floatArray(light.base))
                    .append(", \"axisX\": ").append(floatArray(light.axisX))
                    .append(", \"axisY\": ").append(floatArray(light.axisY))
                    .append(", \"entries\": ").append(light.entries.size())
                    .append(", \"levelRef\": ").append(light.level)
                    .append(", \"trailer\": ").append(light.trailer).append('}');
        }
        out.append("\n  ],\n  \"atlases\": [\n");
        for (int a = 0; a < model.atlases.size(); a++) {
            Atlas atlas = model.atlases.get(a);
            if (a > 0) {
                out.append(",\n");
            }
            out.append("    {\"index\": ").append(a).append(", \"ownerRef\": ").append(atlas.owner)
                    .append(", \"lightmaps\": ").append(intArray(atlas.lightmaps)).append(", \"variants\": [");
            for (int v = 0; v < atlas.variants.size(); v++) {
                Variant variant = atlas.variants.get(v);
                if (v > 0) {
                    out.append(',');
                }
                out.append("{\"variant\": ").append(v)
                        .append(", \"used\": ").append(used.contains(a + ":" + v))
                        .append(", \"levelRef\": ").append(variant.level)
                        .append(", \"lightmaps\": ").append(intArray(variant.lightmaps))
                        .append(", \"revision\": ").append(variant.revision)
                        .append(", \"staticRevision\": ").append(variant.staticRevision)
                        .append(", \"format\": ").append(variant.format)
                        .append(", \"width\": ").append(variant.width)
                        .append(", \"height\": ").append(variant.height)
                        .append(", \"fullBytes\": ").append(variant.full.length)
                        .append(", \"halfBytes\": ").append(variant.half.length)
                        .append(", \"fullEnd\": ").append(variant.fullEnd)
                        .append(", \"halfEnd\": ").append(variant.halfEnd).append('}');
            }
            out.append("]}");
        }
        out.append("\n  ]\n}\n");
    }

    private static BufferedImage decodeDxt1(Variant variant) {
        require(variant.format == 3, "only saved DXT1 atlases are supported, format=" + variant.format);
        int width = variant.width;
        int height = variant.height;
        int blocksX = (width + 3) / 4;
        int blocksY = (height + 3) / 4;
        int expected = blocksX * blocksY * 8;
        require(variant.full.length == expected,
                "DXT1 bytes=" + variant.full.length + " expected=" + expected);
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int by = 0; by < blocksY; by++) {
            for (int bx = 0; bx < blocksX; bx++) {
                int offset = (by * blocksX + bx) * 8;
                int c0 = u16(variant.full, offset);
                int c1 = u16(variant.full, offset + 2);
                int[] colors = new int[4];
                colors[0] = rgb565(c0);
                colors[1] = rgb565(c1);
                if (c0 > c1) {
                    colors[2] = mix(colors[0], colors[1], 2, 1, 3);
                    colors[3] = mix(colors[0], colors[1], 1, 2, 3);
                } else {
                    colors[2] = mix(colors[0], colors[1], 1, 1, 2);
                    colors[3] = 0;
                }
                long bits = Integer.toUnsignedLong((variant.full[offset + 4] & 0xff)
                        | ((variant.full[offset + 5] & 0xff) << 8)
                        | ((variant.full[offset + 6] & 0xff) << 16)
                        | ((variant.full[offset + 7] & 0xff) << 24));
                for (int y = 0; y < 4; y++) {
                    int py = by * 4 + y;
                    if (py >= height) {
                        break;
                    }
                    for (int x = 0; x < 4; x++) {
                        int px = bx * 4 + x;
                        if (px >= width) {
                            continue;
                        }
                        int index = (int) ((bits >>> (2 * (y * 4 + x))) & 3);
                        image.setRGB(px, py, colors[index]);
                    }
                }
            }
        }
        return image;
    }

    private static int rgb565(int color) {
        int r = (color >>> 11) & 31;
        int g = (color >>> 5) & 63;
        int b = color & 31;
        r = (r << 3) | (r >>> 2);
        g = (g << 2) | (g >>> 4);
        b = (b << 3) | (b >>> 2);
        return 0xff000000 | (r << 16) | (g << 8) | b;
    }

    private static int mix(int a, int b, int aw, int bw, int divisor) {
        int r = (((a >>> 16) & 255) * aw + ((b >>> 16) & 255) * bw) / divisor;
        int g = (((a >>> 8) & 255) * aw + ((b >>> 8) & 255) * bw) / divisor;
        int blue = ((a & 255) * aw + (b & 255) * bw) / divisor;
        return 0xff000000 | (r << 16) | (g << 8) | blue;
    }

    private static int u16(byte[] data, int at) {
        return (data[at] & 255) | ((data[at + 1] & 255) << 8);
    }

    private static boolean isFloor(Model model, Surf surf) {
        float[] normal = at(model.vectors, surf.vNormal);
        if (normal == null) {
            throw new IllegalStateException("BSP surface has no normal: " + surf.vNormal);
        }
        float n2 = normal[0] * normal[0] + normal[1] * normal[1] + normal[2] * normal[2];
        return n2 > 1.0e-8f && normal[2] * normal[2] >= 0.7225f * n2;
    }

    private static boolean contains(float[] b, float[] p) {
        return p[0] >= b[0] && p[0] <= b[3]
                && p[1] >= b[1] && p[1] <= b[4]
                && p[2] >= b[2] && p[2] <= b[5];
    }

    private static float project(float[] point, float[] origin, float[] axis) {
        if (point == null || origin == null || axis == null) {
            return 0f;
        }
        return (point[0] - origin[0]) * axis[0]
                + (point[1] - origin[1]) * axis[1]
                + (point[2] - origin[2]) * axis[2];
    }

    private static float[] at(List<float[]> values, int index) {
        return index < 0 || index >= values.size() ? null : values.get(index);
    }

    private static float[] vector(Bytes in) {
        return new float[]{f32(in), f32(in), f32(in)};
    }

    private static float[] floats(Bytes in, int count) {
        float[] values = new float[count];
        for (int i = 0; i < count; i++) {
            values[i] = f32(in);
        }
        return values;
    }

    private static float f32(Bytes in) {
        return Float.intBitsToFloat(in.i32());
    }

    private static int count(Bytes in, String what, int minimumBytes) {
        int count = in.compact();
        require(count >= 0 && (long) count * minimumBytes <= in.remaining(),
                what + " count=" + count + " remaining=" + in.remaining());
        return count;
    }

    private static void skip(Bytes in, int count, int width, String what) {
        long bytes = (long) count * width;
        require(bytes >= 0 && bytes <= in.remaining(), what + " bytes=" + bytes);
        skip(in, (int) bytes);
    }

    private static void skip(Bytes in, int bytes) {
        require(bytes >= 0 && bytes <= in.remaining(), "skip=" + bytes + " remaining=" + in.remaining());
        in.pos += bytes;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }

    private static String number(float value) {
        if (!Float.isFinite(value)) {
            throw new IllegalStateException("non-finite export value");
        }
        return String.format(Locale.US, "%.9g", value);
    }

    private static String floatArray(float[] values) {
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                out.append(',');
            }
            out.append(number(values[i]));
        }
        return out.append(']').toString();
    }

    private static String intArray(int[] values) {
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                out.append(',');
            }
            out.append(values[i]);
        }
        return out.append(']').toString();
    }

    private static final class Model {
        final List<float[]> vectors = new ArrayList<>();
        final List<float[]> points = new ArrayList<>();
        final List<Node> nodes = new ArrayList<>();
        final List<Surf> surfs = new ArrayList<>();
        final List<Vert> verts = new ArrayList<>();
        final List<Integer> zoneActors = new ArrayList<>();
        final List<Lightmap> lightmaps = new ArrayList<>();
        final List<Atlas> atlases = new ArrayList<>();
        int shared;
        int polys;
        int count0;
        int count1;
        int lightLeaves;
        int collision;
        int end;
        int consumed;
        int bodySize;
    }

    private static final class Node {
        float[] plane;
        int flags;
        int iVertPool;
        int iSurf;
        int iBack;
        int iFront;
        int iPlane;
        int iCollisionBound;
        int iRenderBound;
        int zone0;
        int zone1;
        int numVertices;
        int leaf0;
        int leaf1;
        int iSection;
        int iFirstVertex;
        int iLightMap;
    }

    private static final class Surf {
        int material;
        int flags;
        int pBase;
        int vNormal;
        int textureU;
        int textureV;
        int brushPoly;
        int actor;
        float[] plane;
        float lightMapScale;
        int licenseTail;
    }

    private record Vert(int point, int side) {
    }

    private static final class Lightmap {
        int texture;
        int surface;
        int zone;
        int offsetX;
        int offsetY;
        int sizeX;
        int sizeY;
        float[] matrix;
        float[] base;
        float[] axisX;
        float[] axisY;
        final List<Entry> entries = new ArrayList<>();
        int level;
        int trailer;
    }

    private static final class Entry {
        int light;
        int bitmapBytes;
        int sizeX;
        int sizeY;
        int stride;
        int minX;
        int minY;
        int maxX;
        int maxY;
    }

    private static final class Atlas {
        final List<Variant> variants = new ArrayList<>();
        int[] lightmaps;
        int owner;
    }

    private static final class Variant {
        int level;
        int[] lightmaps;
        long time;
        int revision;
        int fullEnd;
        byte[] full;
        int halfEnd;
        byte[] half;
        int format;
        int width;
        int height;
        int staticRevision;
    }

    private static final class Face {
        int node;
        int surface;
        int flags;
        float lightMapScale;
        String texture;
        String texturePackage = "";
        UnrBspWater.Descriptor water;
        float[][] world;
        float[] u;
        float[] v;
        float centerU;
        float centerV;
        int lightmap;
        int atlas;
        int variant;
        float[] lightU;
        float[] lightV;
    }
}
