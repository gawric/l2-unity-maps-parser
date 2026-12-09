package l2unpacker;

import acmi.l2.clientmod.io.UnrealPackage;
import acmi.l2.clientmod.unreal.UnrealSerializerFactory;
import acmi.l2.clientmod.unreal.engine.StaticMesh;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The visibility ray inside UTerrainSector::MakeIntensityMap.
 * End is the vertex plus its normal. Start is End minus the safe
 * direction times 720896. Flags 0x197 skip terrain LineCheck, so the
 * occluders here are placed static meshes.
 * <p>
 * EMERGENCY ONLY. The terrain sun grid is already stored in the map.
 * Take it with Output/ExtractStoredIntensity.java. This ray is the fallback
 * rebake in PackageCommands.writeIntensityGrid: it misses BSP brushes and
 * hardcodes azimuth and tilt, so do not ship its grid as the client shadow.
 */
final class TerrainSunShadow {
    static final float RAY_LENGTH = Float.intBitsToFloat(0x49300000);
    private static final int CELL = 4096;
    private static final Pattern NUMBER = Pattern.compile("[-+]?(?:\\d+\\.?\\d*|\\.\\d+)");

    final float[] triangles;
    final Map<Long, int[]> cells;
    final int triangleCount;
    final TriangleRef[] owners;

    static final class TriangleRef {
        final String actor;
        final int actorIndex;
        final String mesh;
        final int localTriangle;

        TriangleRef(String actor, int actorIndex, String mesh, int localTriangle) {
            this.actor = actor;
            this.actorIndex = actorIndex;
            this.mesh = mesh;
            this.localTriangle = localTriangle;
        }
    }

    static final class RayHit {
        final int triangle;
        final TriangleRef ref;
        final float u;
        final float v;
        final float w;

        RayHit(int triangle, TriangleRef ref, float u, float v, float w) {
            this.triangle = triangle;
            this.ref = ref;
            this.u = u;
            this.v = v;
            this.w = w;
        }
    }

    private TerrainSunShadow(float[] triangles, Map<Long, int[]> cells, int triangleCount, TriangleRef[] owners) {
        this.triangles = triangles;
        this.cells = cells;
        this.triangleCount = triangleCount;
        this.owners = owners;
    }

    static TerrainSunShadow load(UnrealPackage up, UnrealSerializerFactory factory) {
        Map<String, UnrealPackage.Entry<?>> imports = new HashMap<>();
        for (UnrealPackage.ImportEntry entry : up.getImportTable()) {
            imports.put(entry.getObjectFullName().toLowerCase(Locale.ROOT), entry);
            imports.put(entry.getObjectInnerFullName().toLowerCase(Locale.ROOT), entry);
        }
        Map<String, StaticMesh> meshes = new HashMap<>();
        List<Float> raw = new ArrayList<>();
        List<TriangleRef> owners = new ArrayList<>();
        for (UnrealPackage.ExportEntry actor : up.getExportTable()) {
            if (!"StaticMeshActor".equalsIgnoreCase(actorClass(actor))) {
                continue;
            }
            Map<String, String> props = EffectDecompiler.readTaggedProperties(up, actor);
            if ("False".equalsIgnoreCase(props.get("bShadowCast"))) {
                continue;
            }
            String meshName = referenceFullName(props.get("StaticMesh"));
            if (meshName.isBlank()) {
                continue;
            }
            StaticMesh mesh = meshes.get(meshName);
            if (mesh == null && !meshes.containsKey(meshName)) {
                mesh = resolve(factory, imports, meshName);
                meshes.put(meshName, mesh);
            }
            if (mesh == null || mesh.vertexStream == null || mesh.vertexStream.vert == null
                    || mesh.indexStream1 == null || mesh.indexStream1.indices == null) {
                continue;
            }
            float[] location = parseVector(props.get("Location"));
            float[] rotation = parseVector(props.get("Rotation"));
            float scale = parseScale(props.get("DrawScale"));
            addActor(raw, owners, mesh, meshName, actor.getObjectFullName(), actor.getIndex(), location, rotation, scale);
        }
        float[] triangles = new float[raw.size()];
        for (int i = 0; i < raw.size(); i++) {
            triangles[i] = raw.get(i);
        }
        return new TerrainSunShadow(
                triangles,
                bucket(triangles),
                triangles.length / 9,
                owners.toArray(TriangleRef[]::new));
    }

    RayHit firstHit(float sx, float sy, float sz, float ex, float ey, float ez) {
        float dx = ex - sx;
        float dy = ey - sy;
        float dz = ez - sz;
        float length = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        int steps = Math.max(1, (int) (length / (CELL * 0.5f)));
        long previous = Long.MIN_VALUE;
        for (int step = 0; step <= steps; step++) {
            float t = step / (float) steps;
            int cx = (int) Math.floor((sx + dx * t) / CELL);
            int cy = (int) Math.floor((sy + dy * t) / CELL);
            int cz = (int) Math.floor((sz + dz * t) / CELL);
            long packed = key(cx, cy, cz);
            if (packed == previous) {
                continue;
            }
            previous = packed;
            int[] list = cells.get(key(cx, cy, cz));
            if (list == null) {
                continue;
            }
            for (int triangle : list) {
                float[] solved = solve(triangles, triangle, sx, sy, sz, dx, dy, dz);
                if (solved != null && accepted(solved[0], solved[1], solved[2])) {
                    TriangleRef ref = triangle >= 0 && triangle < owners.length ? owners[triangle] : null;
                    return new RayHit(triangle, ref, solved[0], solved[1], solved[2]);
                }
            }
        }
        return null;
    }

    float[] coefficients(int triangle, float sx, float sy, float sz, float ex, float ey, float ez) {
        return solve(triangles, triangle, sx, sy, sz, ex - sx, ey - sy, ez - sz);
    }

    float[] corner(int triangle, int vertex) {
        int i = triangle * 9 + vertex * 3;
        return new float[]{triangles[i], triangles[i + 1], triangles[i + 2]};
    }

    static final class DualHit {
        final RayHit strict;
        final RayHit loose;

        DualHit(RayHit strict, RayHit loose) {
            this.strict = strict;
            this.loose = loose;
        }
    }

    /**
     * One walk, two end gates. Strict is the bake rule {@code w < 0.999}.
     * Loose keeps every other test and accepts {@code w < 1}.
     * The first strict hit is the same triangle {@link #firstHit} would return.
     */
    DualHit classify(float sx, float sy, float sz, float ex, float ey, float ez) {
        float dx = ex - sx;
        float dy = ey - sy;
        float dz = ez - sz;
        float length = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        int steps = Math.max(1, (int) (length / (CELL * 0.5f)));
        long previous = Long.MIN_VALUE;
        RayHit loose = null;
        for (int step = 0; step <= steps; step++) {
            float t = step / (float) steps;
            int cx = (int) Math.floor((sx + dx * t) / CELL);
            int cy = (int) Math.floor((sy + dy * t) / CELL);
            int cz = (int) Math.floor((sz + dz * t) / CELL);
            long packed = key(cx, cy, cz);
            if (packed == previous) {
                continue;
            }
            previous = packed;
            int[] list = cells.get(key(cx, cy, cz));
            if (list == null) {
                continue;
            }
            for (int triangle : list) {
                float[] solved = solve(triangles, triangle, sx, sy, sz, dx, dy, dz);
                if (solved == null) {
                    continue;
                }
                float u = solved[0];
                float v = solved[1];
                float w = solved[2];
                if (u < 0f || u > 1f || v < 0f || u + v > 1f || !(w > 0.001f && w < 1f)) {
                    continue;
                }
                TriangleRef ref = triangle >= 0 && triangle < owners.length ? owners[triangle] : null;
                RayHit hit = new RayHit(triangle, ref, u, v, w);
                if (loose == null) {
                    loose = hit;
                }
                if (w < 0.999f) {
                    return new DualHit(hit, loose);
                }
            }
        }
        return new DualHit(null, loose);
    }

    boolean blocked(float sx, float sy, float sz, float ex, float ey, float ez) {
        return firstHit(sx, sy, sz, ex, ey, ez) != null;
    }

    static final class NearHit {
        final int triangle;
        final TriangleRef ref;
        final float u;
        final float v;
        final float w;
        final float outside;
        final String reason;
        final float gapUu;

        NearHit(int triangle, TriangleRef ref, float u, float v, float w, float outside, String reason, float gapUu) {
            this.triangle = triangle;
            this.ref = ref;
            this.u = u;
            this.v = v;
            this.w = w;
            this.outside = outside;
            this.reason = reason;
            this.gapUu = gapUu;
        }
    }

    static final class Probe {
        final NearHit accepted;
        final NearHit nearestOnSegment;
        final NearHit nearestPastEnd;
        final float nearestMeshUu;
        final String nearestMesh;
        final String nearestActor;
        final float nearestTriangleUu;

        Probe(NearHit accepted, NearHit nearestOnSegment, NearHit nearestPastEnd,
                float nearestMeshUu, String nearestMesh, String nearestActor, float nearestTriangleUu) {
            this.accepted = accepted;
            this.nearestOnSegment = nearestOnSegment;
            this.nearestPastEnd = nearestPastEnd;
            this.nearestMeshUu = nearestMeshUu;
            this.nearestMesh = nearestMesh;
            this.nearestActor = nearestActor;
            this.nearestTriangleUu = nearestTriangleUu;
        }
    }

    /**
     * Every triangle against this ray, before the bake's accept test.
     * {@code accepted} is the loose hit {@code w < 1}. {@code nearestOnSegment}
     * is the smallest barycentric miss with {@code w} still on the segment.
     * {@code nearestPastEnd} is an inside-triangle hit just beyond the vertex.
     */
    Probe probe(float sx, float sy, float sz, float ex, float ey, float ez) {
        float dx = ex - sx;
        float dy = ey - sy;
        float dz = ez - sz;
        float length = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        NearHit accepted = null;
        NearHit nearestOnSegment = null;
        NearHit nearestPastEnd = null;
        float nearestMeshUu = Float.POSITIVE_INFINITY;
        String nearestMesh = "";
        String nearestActor = "";
        float nearestTriangleUu = Float.POSITIVE_INFINITY;
        for (int triangle = 0; triangle < triangleCount; triangle++) {
            int base = triangle * 9;
            float minX = min(triangles[base], triangles[base + 3], triangles[base + 6]);
            float maxX = max(triangles[base], triangles[base + 3], triangles[base + 6]);
            float minY = min(triangles[base + 1], triangles[base + 4], triangles[base + 7]);
            float maxY = max(triangles[base + 1], triangles[base + 4], triangles[base + 7]);
            float minZ = min(triangles[base + 2], triangles[base + 5], triangles[base + 8]);
            float maxZ = max(triangles[base + 2], triangles[base + 5], triangles[base + 8]);
            float box = boxDistance(ex, ey, ez, minX, minY, minZ, maxX, maxY, maxZ);
            if (box < nearestMeshUu) {
                nearestMeshUu = box;
                TriangleRef ref = triangle < owners.length ? owners[triangle] : null;
                nearestMesh = ref == null ? "" : ref.mesh;
                nearestActor = ref == null ? "" : ref.actor;
            }
            if (box < 2500f) {
                float triangleDistance = distanceToTriangle(triangles, triangle, ex, ey, ez);
                if (triangleDistance < nearestTriangleUu) {
                    nearestTriangleUu = triangleDistance;
                }
            }
            if (box > 8000f) {
                continue;
            }
            float[] solved = solve(triangles, triangle, sx, sy, sz, dx, dy, dz);
            if (solved == null) {
                continue;
            }
            float u = solved[0];
            float v = solved[1];
            float w = solved[2];
            float outside = outside(u, v);
            TriangleRef ref = triangle < owners.length ? owners[triangle] : null;
            if (outside == 0f && w > 0.001f && w < 1f) {
                if (accepted == null || w > accepted.w) {
                    accepted = new NearHit(triangle, ref, u, v, w, 0f, "accepted", 0f);
                }
                continue;
            }
            if (outside == 0f && w >= 1f) {
                float gap = (w - 1f) * length;
                if (nearestPastEnd == null || gap < nearestPastEnd.gapUu) {
                    nearestPastEnd = new NearHit(triangle, ref, u, v, w, 0f, "w-past-end", gap);
                }
                continue;
            }
            if (w > 0.001f && w < 1f && (nearestOnSegment == null || outside < nearestOnSegment.outside)) {
                float px = sx + dx * w;
                float py = sy + dy * w;
                float pz = sz + dz * w;
                float gap = distanceToTriangle(triangles, triangle, px, py, pz);
                nearestOnSegment = new NearHit(triangle, ref, u, v, w, outside, outsideReason(u, v), gap);
            }
        }
        return new Probe(
                accepted, nearestOnSegment, nearestPastEnd, nearestMeshUu, nearestMesh, nearestActor, nearestTriangleUu);
    }

    private static float distanceToTriangle(float[] t, int triangle, float px, float py, float pz) {
        int i = triangle * 9;
        float ax = t[i];
        float ay = t[i + 1];
        float az = t[i + 2];
        float abx = t[i + 3] - ax;
        float aby = t[i + 4] - ay;
        float abz = t[i + 5] - az;
        float acx = t[i + 6] - ax;
        float acy = t[i + 7] - ay;
        float acz = t[i + 8] - az;
        float apx = px - ax;
        float apy = py - ay;
        float apz = pz - az;
        float d1 = abx * apx + aby * apy + abz * apz;
        float d2 = acx * apx + acy * apy + acz * apz;
        if (d1 <= 0f && d2 <= 0f) {
            return (float) Math.sqrt(apx * apx + apy * apy + apz * apz);
        }
        float bpx = px - t[i + 3];
        float bpy = py - t[i + 4];
        float bpz = pz - t[i + 5];
        float d3 = abx * bpx + aby * bpy + abz * bpz;
        float d4 = acx * bpx + acy * bpy + acz * bpz;
        if (d3 >= 0f && d4 <= d3) {
            return (float) Math.sqrt(bpx * bpx + bpy * bpy + bpz * bpz);
        }
        float vc = d1 * d4 - d3 * d2;
        if (vc <= 0f && d1 >= 0f && d3 <= 0f) {
            float v = d1 / (d1 - d3);
            float x = ax + abx * v - px;
            float y = ay + aby * v - py;
            float z = az + abz * v - pz;
            return (float) Math.sqrt(x * x + y * y + z * z);
        }
        float cpx = px - t[i + 6];
        float cpy = py - t[i + 7];
        float cpz = pz - t[i + 8];
        float d5 = abx * cpx + aby * cpy + abz * cpz;
        float d6 = acx * cpx + acy * cpy + acz * cpz;
        if (d6 >= 0f && d5 <= d6) {
            return (float) Math.sqrt(cpx * cpx + cpy * cpy + cpz * cpz);
        }
        float vb = d5 * d2 - d1 * d6;
        if (vb <= 0f && d2 >= 0f && d6 <= 0f) {
            float w = d2 / (d2 - d6);
            float x = ax + acx * w - px;
            float y = ay + acy * w - py;
            float z = az + acz * w - pz;
            return (float) Math.sqrt(x * x + y * y + z * z);
        }
        float va = d3 * d6 - d5 * d4;
        if (va <= 0f && (d4 - d3) >= 0f && (d5 - d6) >= 0f) {
            float w = (d4 - d3) / ((d4 - d3) + (d5 - d6));
            float x = t[i + 3] + (t[i + 6] - t[i + 3]) * w - px;
            float y = t[i + 4] + (t[i + 7] - t[i + 4]) * w - py;
            float z = t[i + 5] + (t[i + 8] - t[i + 5]) * w - pz;
            return (float) Math.sqrt(x * x + y * y + z * z);
        }
        float denom = 1f / (va + vb + vc);
        float v = vb * denom;
        float w = vc * denom;
        float x = ax + abx * v + acx * w - px;
        float y = ay + aby * v + acy * w - py;
        float z = az + abz * v + acz * w - pz;
        return (float) Math.sqrt(x * x + y * y + z * z);
    }

    private static float outside(float u, float v) {
        float sum = u + v - 1f;
        return Math.max(0f, -u) + Math.max(0f, -v) + Math.max(0f, sum);
    }

    private static String outsideReason(float u, float v) {
        if (u < 0f) {
            return "u";
        }
        if (v < 0f) {
            return "v";
        }
        if (u > 1f) {
            return "u";
        }
        if (v > 1f) {
            return "v";
        }
        return "u+v";
    }

    private static float boxDistance(
            float x, float y, float z,
            float minX, float minY, float minZ,
            float maxX, float maxY, float maxZ) {
        float dx = axis(x, minX, maxX);
        float dy = axis(y, minY, maxY);
        float dz = axis(z, minZ, maxZ);
        return (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static float axis(float value, float min, float max) {
        if (value < min) {
            return min - value;
        }
        if (value > max) {
            return value - max;
        }
        return 0f;
    }

    private static boolean accepted(float u, float v, float w) {
        if (u < 0f || u > 1f) {
            return false;
        }
        if (v < 0f || u + v > 1f) {
            return false;
        }
        return w > 0.001f && w < 0.999f;
    }

    private static float[] solve(float[] t, int triangle, float sx, float sy, float sz, float dx, float dy, float dz) {
        int i = triangle * 9;
        float ax = t[i];
        float ay = t[i + 1];
        float az = t[i + 2];
        float bx = t[i + 3] - ax;
        float by = t[i + 4] - ay;
        float bz = t[i + 5] - az;
        float cx = t[i + 6] - ax;
        float cy = t[i + 7] - ay;
        float cz = t[i + 8] - az;
        float px = dy * cz - dz * cy;
        float py = dz * cx - dx * cz;
        float pz = dx * cy - dy * cx;
        float det = bx * px + by * py + bz * pz;
        if (det > -1e-6f && det < 1e-6f) {
            return null;
        }
        float inv = 1f / det;
        float tx = sx - ax;
        float ty = sy - ay;
        float tz = sz - az;
        float u = (tx * px + ty * py + tz * pz) * inv;
        float qx = ty * bz - tz * by;
        float qy = tz * bx - tx * bz;
        float qz = tx * by - ty * bx;
        float v = (dx * qx + dy * qy + dz * qz) * inv;
        float w = (cx * qx + cy * qy + cz * qz) * inv;
        return new float[]{u, v, w};
    }

    private static void addActor(
            List<Float> raw,
            List<TriangleRef> owners,
            StaticMesh mesh,
            String meshName,
            String actorName,
            int actorIndex,
            float[] location,
            float[] rotation,
            float scale) {
        float yaw = rotation[1] * (float) (Math.PI / 32768.0);
        float pitch = rotation[0] * (float) (Math.PI / 32768.0);
        float roll = rotation[2] * (float) (Math.PI / 32768.0);
        float cy = (float) Math.cos(yaw);
        float sy = (float) Math.sin(yaw);
        float cp = (float) Math.cos(pitch);
        float sp = (float) Math.sin(pitch);
        float cr = (float) Math.cos(roll);
        float sr = (float) Math.sin(roll);
        StaticMesh.StaticMeshVertex[] vertices = mesh.vertexStream.vert;
        int[] indices = mesh.indexStream1.indices;
        int count = indices.length - indices.length % 3;
        for (int i = 0; i < count; i += 3) {
            if (indices[i] < 0 || indices[i + 1] < 0 || indices[i + 2] < 0
                    || indices[i] >= vertices.length || indices[i + 1] >= vertices.length || indices[i + 2] >= vertices.length) {
                continue;
            }
            put(raw, vertices[indices[i]], location, scale, cy, sy, cp, sp, cr, sr);
            put(raw, vertices[indices[i + 1]], location, scale, cy, sy, cp, sp, cr, sr);
            put(raw, vertices[indices[i + 2]], location, scale, cy, sy, cp, sp, cr, sr);
            owners.add(new TriangleRef(actorName, actorIndex, meshName, i / 3));
        }
    }

    private static void put(
            List<Float> raw,
            StaticMesh.StaticMeshVertex vertex,
            float[] location,
            float scale,
            float cy,
            float sy,
            float cp,
            float sp,
            float cr,
            float sr) {
        float lx = vertex.pos.x * scale;
        float ly = vertex.pos.y * scale;
        float lz = vertex.pos.z * scale;
        raw.add(location[0] + cp * cy * lx + (sr * sp * cy - cr * sy) * ly + (-cr * sp * cy - sr * sy) * lz);
        raw.add(location[1] + cp * sy * lx + (sr * sp * sy + cr * cy) * ly + (-cr * sp * sy + sr * cy) * lz);
        raw.add(location[2] + sp * lx - sr * cp * ly + cr * cp * lz);
    }

    private static Map<Long, int[]> bucket(float[] triangles) {
        Map<Long, List<Integer>> lists = new HashMap<>();
        int count = triangles.length / 9;
        for (int i = 0; i < count; i++) {
            int base = i * 9;
            float minX = min(triangles[base], triangles[base + 3], triangles[base + 6]);
            float maxX = max(triangles[base], triangles[base + 3], triangles[base + 6]);
            float minY = min(triangles[base + 1], triangles[base + 4], triangles[base + 7]);
            float maxY = max(triangles[base + 1], triangles[base + 4], triangles[base + 7]);
            float minZ = min(triangles[base + 2], triangles[base + 5], triangles[base + 8]);
            float maxZ = max(triangles[base + 2], triangles[base + 5], triangles[base + 8]);
            int x0 = (int) Math.floor(minX / CELL);
            int x1 = (int) Math.floor(maxX / CELL);
            int y0 = (int) Math.floor(minY / CELL);
            int y1 = (int) Math.floor(maxY / CELL);
            int z0 = (int) Math.floor(minZ / CELL);
            int z1 = (int) Math.floor(maxZ / CELL);
            for (int z = z0; z <= z1; z++) {
                for (int y = y0; y <= y1; y++) {
                    for (int x = x0; x <= x1; x++) {
                        lists.computeIfAbsent(key(x, y, z), ignored -> new ArrayList<>()).add(i);
                    }
                }
            }
        }
        Map<Long, int[]> cells = new HashMap<>();
        for (Map.Entry<Long, List<Integer>> entry : lists.entrySet()) {
            List<Integer> list = entry.getValue();
            int[] values = new int[list.size()];
            for (int i = 0; i < list.size(); i++) {
                values[i] = list.get(i);
            }
            cells.put(entry.getKey(), values);
        }
        return cells;
    }

    private static StaticMesh resolve(UnrealSerializerFactory factory, Map<String, UnrealPackage.Entry<?>> imports, String meshName) {
        UnrealPackage.Entry<?> entry = imports.get(meshName.toLowerCase(Locale.ROOT));
        if (entry == null) {
            return null;
        }
        try {
            acmi.l2.clientmod.unreal.core.Object object = factory.getOrCreateObject(entry);
            return object instanceof StaticMesh mesh ? mesh : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String actorClass(UnrealPackage.ExportEntry entry) {
        try {
            String name = entry.getFullClassName();
            int dot = name.lastIndexOf('.');
            return dot >= 0 ? name.substring(dot + 1) : name;
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String referenceFullName(String value) {
        if (value == null) {
            return "";
        }
        int first = value.indexOf('\'');
        int last = value.lastIndexOf('\'');
        return first >= 0 && last > first ? value.substring(first + 1, last) : value;
    }

    static float[] readOrigin(Map<String, String> props) {
        return readOrigin(props, null);
    }

    static float[] readOrigin(Map<String, String> props, byte[] raw) {
        return readOrigin(props, raw, null);
    }

    static float[] readOrigin(Map<String, String> props, byte[] raw, byte[] unread) {
        float[] scanned = scanLayer0ToWorld(raw);
        if (scanned == null) {
            scanned = scanLayer0ToWorld(unread);
        }
        if (scanned != null) {
            return scanned;
        }
        float[] origin = new float[]{768f, -1792f, 32225.859375f};
        if (props == null) {
            return origin;
        }
        for (String value : props.values()) {
            if (value == null) {
                continue;
            }
            int at = value.indexOf("ToWorld(0)=");
            if (at < 0) {
                continue;
            }
            float[] parsed = parseVector(value.substring(at));
            if (parsed[0] != 0f || parsed[1] != 0f || parsed[2] != 0f) {
                return parsed;
            }
        }
        return origin;
    }

    // Layer 0 ToWorld is an FCoords: origin, X axis (128,0,0), Y axis (0,128,0), Z axis (0,0,76/256).
    // Tagged properties omit it, and the 17_25 fallback would place every other map on 17_25.
    private static float[] scanLayer0ToWorld(byte[] raw) {
        if (raw == null || raw.length < 48) {
            return null;
        }
        float zAxis = 76f / 256f;
        for (int i = 0; i + 48 <= raw.length; i++) {
            float xx = floatAt(raw, i + 12);
            float yy = floatAt(raw, i + 28);
            float zz = floatAt(raw, i + 44);
            boolean axes = xx == 128f && yy == 128f && (zz == zAxis || zz == 76f);
            if (!axes) {
                continue;
            }
            if (floatAt(raw, i + 16) != 0f || floatAt(raw, i + 20) != 0f
                    || floatAt(raw, i + 24) != 0f || floatAt(raw, i + 32) != 0f
                    || floatAt(raw, i + 36) != 0f || floatAt(raw, i + 40) != 0f) {
                continue;
            }
            float ox = floatAt(raw, i);
            float oy = floatAt(raw, i + 4);
            float oz = floatAt(raw, i + 8);
            if (!Float.isFinite(ox) || !Float.isFinite(oy) || !Float.isFinite(oz)) {
                continue;
            }
            if (Math.abs(ox) > 100000f || Math.abs(oy) > 100000f || Math.abs(oz) > 1000000f) {
                continue;
            }
            return new float[]{ox, oy, oz};
        }
        return null;
    }

    private static float floatAt(byte[] raw, int offset) {
        int bits = (raw[offset] & 0xff)
                | ((raw[offset + 1] & 0xff) << 8)
                | ((raw[offset + 2] & 0xff) << 16)
                | ((raw[offset + 3] & 0xff) << 24);
        return Float.intBitsToFloat(bits);
    }

    private static float[] parseVector(String text) {
        float[] value = new float[3];
        if (text == null) {
            return value;
        }
        Matcher matcher = NUMBER.matcher(text);
        for (int i = 0; i < 3 && matcher.find(); i++) {
            value[i] = Float.parseFloat(matcher.group());
        }
        return value;
    }

    private static float parseScale(String text) {
        if (text == null || text.isBlank()) {
            return 1f;
        }
        Matcher matcher = NUMBER.matcher(text);
        return matcher.find() ? Float.parseFloat(matcher.group()) : 1f;
    }

    private static long key(int x, int y, int z) {
        return ((long) x & 0x1FFFFF) | (((long) y & 0x1FFFFF) << 21) | (((long) z & 0x1FFFFF) << 42);
    }

    private static float min(float a, float b, float c) {
        return Math.min(a, Math.min(b, c));
    }

    private static float max(float a, float b, float c) {
        return Math.max(a, Math.max(b, c));
    }
}
