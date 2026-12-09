package savemap;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Fills the surfaces a High Elf map actually draws.
 *
 * The game does this in UModel::BuildRenderData: it walks FBspNode of the
 * level model, not the brush FPoly list. Those source faces are the uncut
 * boxes. The node record on disk is the one the Interlude ModelTailReader
 * already decoded, and High Elf still writes it. iVertPool is the first
 * compact index, iSurf the second, and NumVertices is the third byte after
 * the two spheres. Points in the level model are already world Unreal units.
 *
 * The level model is the Model export with the most nodes. Brush models in the
 * same package are a handful of nodes each.
 *
 *   java -cp SaveMap/out savemap.BspSurface map.unr out.txt [minX minY minZ maxX maxY maxZ]
 *
 * Walls only. Floors from this same model are already placed. Each triangle is
 * four lines, vertices in Unity meters, winding flipped for (y, z, x):
 * texture
 * x y z u v
 * UV is the value UModel::BuildRenderData stores. U is the point dotted with
 * TextureU and divided by the texture width, V the same with TextureV and the
 * height. V is negated because the engine's zero is the top of the bitmap and
 * Unity's zero is the bottom.
 */
public final class BspSurface {
    private static final int PF_INVISIBLE = 1;
    private static final float UU = 52.5f;
    private static final Map<String, MapPackage> OPENED = new HashMap<>();
    private static final Map<Integer, TexSize> SIZES = new HashMap<>();
    private static Path clientRoot;

    private BspSurface() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2 && args.length != 8) {
            throw new IllegalArgumentException(
                    "usage: BspSurface <map.unr> <out.txt> [minX minY minZ maxX maxY maxZ]");
        }
        Path in = Path.of(args[0]);
        Path out = Path.of(args[1]);
        Box box = args.length == 8 ? Box.from(args) : null;
        byte[] source = Files.readAllBytes(in);
        PackageCrypt crypt = PackageCrypt.open(source, in.getFileName().toString());
        MapPackage map = PackageReader.read(crypt.decode(source), in.getFileName().toString());

        MapExport export = worldModel(map);
        HouseInspect.ParsedObject props = HouseInspect.parseObject(map, export);
        ModelBsp bsp = readModel(export.body, props.propEnd);
        if (bsp.error != null) {
            throw new IllegalStateException(map.nameText(export.objectName) + " " + bsp.error);
        }
        List<String> lines = new ArrayList<>();
        clientRoot = in.getParent() == null ? null : in.getParent().getParent();
        emit(map, bsp, box, lines);
        if (out.getParent() != null) {
            Files.createDirectories(out.getParent());
        }
        Files.writeString(out, String.join("\n", lines) + "\n");
        System.out.printf(
                Locale.US,
                "%s package=%d/%d nodes=%d surfs=%d points=%d tris=%d file=%s%n",
                map.nameText(export.objectName),
                map.header.version,
                map.header.licensee,
                bsp.nodes.size(),
                bsp.surfs.size(),
                bsp.points.size(),
                lines.size() / 4,
                out);
    }

    /** The drawn world BSP. Every other Model in the package is a brush volume. */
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
            int vectors = count(in, "vectors");
            in.pos += vectors * 12;
            int points = count(in, "points");
            in.pos += points * 12;
            return count(in, "nodes");
        } catch (RuntimeException ex) {
            return 0;
        }
    }

    private static void emit(MapPackage map, ModelBsp bsp, Box box, List<String> lines) {
        for (Node node : bsp.nodes) {
            if (node.numVertices < 3 || node.numVertices > 64) {
                continue;
            }
            if (node.iSurf < 0 || node.iSurf >= bsp.surfs.size()) {
                continue;
            }
            Surf surf = bsp.surfs.get(node.iSurf);
            if ((surf.flags & PF_INVISIBLE) != 0) {
                continue;
            }
            float[][] world = new float[node.numVertices][];
            boolean ok = true;
            boolean inside = box == null;
            for (int v = 0; v < node.numVertices; v++) {
                int pool = node.iVertPool + v;
                if (pool < 0 || pool >= bsp.verts.size()) {
                    ok = false;
                    break;
                }
                int point = bsp.verts.get(pool).point;
                if (point < 0 || point >= bsp.points.size()) {
                    ok = false;
                    break;
                }
                world[v] = bsp.points.get(point);
                if (box != null && box.contains(world[v])) {
                    inside = true;
                }
            }
            if (!ok || !inside) {
                continue;
            }
            if (isFloor(bsp, surf)) {
                continue;
            }
            String texture = textureName(map, surf.material);
            float[] origin = at(bsp.points, surf.pBase);
            float[] axisU = at(bsp.vectors, surf.textureU);
            float[] axisV = at(bsp.vectors, surf.textureV);
            TexSize size = textureSize(map, surf.material, texture);
            for (int v = 1; v < node.numVertices - 1; v++) {
                lines.add(texture);
                int[] order = { 0, v + 1, v };
                for (int k = 0; k < 3; k++) {
                    float[] ue = world[order[k]];
                    float u = project(ue, origin, axisU) / size.u;
                    // The engine's V is zero at the top of the bitmap. Unity's is zero at the bottom.
                    float vv = -project(ue, origin, axisV) / size.v;
                    lines.add(String.format(
                            Locale.US,
                            "%.5f %.5f %.5f %.5f %.5f",
                            ue[1] / UU, ue[2] / UU, ue[0] / UU, u, vv));
                }
            }
        }
    }

    /** Use the stored surface plane: split vertices can differ by float precision on a flat floor. */
    private static boolean isFloor(ModelBsp bsp, Surf surf) {
        float[] normal = at(bsp.vectors, surf.vNormal);
        if (normal == null) {
            throw new IllegalStateException("BSP surface has no normal: " + surf.vNormal);
        }
        float n2 = normal[0] * normal[0] + normal[1] * normal[1] + normal[2] * normal[2];
        return n2 > 1.0e-8f && normal[2] * normal[2] >= 0.7225f * n2;
    }

    /** Allows the lightmapped BSP exporter to use this exact material mapping path. */
    public static void useMap(Path map) {
        useMap(map, null);
    }

    /** A copied UNR still resolves materials against the real client, not its temporary parent. */
    public static void useMap(Path map, Path explicitClientRoot) {
        clientRoot = explicitClientRoot != null
                ? explicitClientRoot
                : map.getParent() == null ? null : map.getParent().getParent();
        OPENED.clear();
        SIZES.clear();
    }

    public record TextureMapping(String name, String packageName, int width, int height) {
    }

    public static TextureMapping textureMapping(MapPackage map, int ref) {
        ResolvedMaterial resolved = resolveMaterial(map, ref, 0);
        String name = resolved == null ? textureName(map, ref) : resolved.name;
        String packageName = resolved == null ? "" : resolved.packageName;
        if (packageName.isEmpty()) {
            packageName = texturePackage(map, ref);
        }
        TexSize size = textureSize(map, ref, name);
        return new TextureMapping(name, packageName, size.u, size.v);
    }

    /** Follow Shader/TexPanner/FinalBlend links to the bitmap used by the client. */
    private static ResolvedMaterial resolveMaterial(MapPackage map, int ref, int depth) {
        if (depth > 8 || ref == 0) {
            return null;
        }
        if (ref > 0) {
            if (ref > map.exports.size()) {
                return null;
            }
            return resolveExport(map, map.exports.get(ref - 1), depth);
        }
        if (-ref > map.imports.size()) {
            return null;
        }
        MapImport imp = map.imports.get(-ref - 1);
        String pkgName = packageName(map, imp);
        MapPackage pkg = openNamed(pkgName);
        if (pkg == null) {
            return null;
        }
        String object = imp.objectText == null ? "" : imp.objectText;
        int dot = object.lastIndexOf('.');
        String shortName = dot >= 0 ? object.substring(dot + 1) : object;
        MapExport exp = findExport(pkg, shortName);
        if (exp == null) {
            exp = findExport(pkg, object);
        }
        return exp == null ? null : resolveExport(pkg, exp, depth);
    }

    private static ResolvedMaterial resolveExport(MapPackage pkg, MapExport exp, int depth) {
        if ("Texture".equals(HouseInspect.shortClass(exp))) {
            return new ResolvedMaterial(pkg.nameText(exp.objectName), sourcePackage(pkg));
        }
        if (depth > 8) {
            return null;
        }
        HouseInspect.ParsedObject parsed = HouseInspect.parseObject(pkg, exp);
        for (HouseInspect.Prop prop : parsed.properties) {
            if (prop.objectRef == 0 || !isMaterialLink(prop.name)) {
                continue;
            }
            ResolvedMaterial nested = resolveMaterial(pkg, prop.objectRef, depth + 1);
            if (nested != null) {
                return nested;
            }
        }
        return null;
    }

    private static String sourcePackage(MapPackage pkg) {
        String name = pkg.sourceName == null ? "" : pkg.sourceName;
        if (name.toLowerCase(Locale.ROOT).endsWith(".unr")) {
            return "";
        }
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static final class ResolvedMaterial {
        final String name;
        final String packageName;

        ResolvedMaterial(String name, String packageName) {
            this.name = name;
            this.packageName = packageName;
        }
    }

    /** External package of the material reference; empty for a map-local material. */
    private static String texturePackage(MapPackage map, int ref) {
        if (ref >= 0 || -ref > map.imports.size()) {
            return "";
        }
        String name = packageName(map, map.imports.get(-ref - 1));
        return name == null ? "" : name;
    }

    private static String textureName(MapPackage map, int ref) {
        String text = HouseInspect.refText(map, ref);
        int colon = text.lastIndexOf(':');
        if (colon >= 0) {
            text = text.substring(colon + 1);
        }
        int dot = text.lastIndexOf('.');
        if (dot >= 0) {
            text = text.substring(dot + 1);
        }
        return text.isEmpty() ? "none" : text;
    }

    private static ModelBsp readModel(byte[] body, int tail) {
        ModelBsp bsp = new ModelBsp();
        try {
            Bytes in = new Bytes(body);
            in.pos = tail;
            if (in.remaining() < 41) {
                bsp.error = "tail shorter than the primitive prefix";
                return bsp;
            }
            in.pos += 41;
            int vectors = count(in, "vectors");
            for (int i = 0; i < vectors; i++) {
                bsp.vectors.add(new float[] { f32(in), f32(in), f32(in) });
            }
            int points = count(in, "points");
            for (int i = 0; i < points; i++) {
                bsp.points.add(new float[] { f32(in), f32(in), f32(in) });
            }
            int nodes = count(in, "nodes");
            for (int i = 0; i < nodes; i++) {
                bsp.nodes.add(readNode(in));
            }
            int surfs = count(in, "surfs");
            for (int i = 0; i < surfs; i++) {
                bsp.surfs.add(readSurf(in));
            }
            int verts = count(in, "verts");
            for (int i = 0; i < verts; i++) {
                Vert vert = new Vert();
                vert.point = in.compact();
                vert.side = in.compact();
                bsp.verts.add(vert);
            }
            return bsp;
        } catch (RuntimeException ex) {
            bsp.error = ex.getMessage();
            return bsp;
        }
    }

    private static Node readNode(Bytes in) {
        in.pos += 24;
        in.u8();
        Node node = new Node();
        node.iVertPool = in.compact();
        node.iSurf = in.compact();
        for (int i = 0; i < 5; i++) {
            in.compact();
        }
        in.pos += 32;
        in.u8();
        in.u8();
        node.numVertices = in.u8();
        in.pos += 20;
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
        in.compact();
        in.compact();
        in.pos += 24;
        return surf;
    }

    private static int count(Bytes in, String what) {
        int count = in.compact();
        if (count < 0 || count > 2_000_000) {
            throw new IllegalStateException("implausible " + what + " count " + count);
        }
        if ((what.equals("vectors") || what.equals("points")) && count > in.remaining() / 12) {
            throw new IllegalStateException(what + " overrun " + count);
        }
        return count;
    }

    private static float f32(Bytes in) {
        return Float.intBitsToFloat(in.i32());
    }

    private static float[] at(List<float[]> list, int index) {
        if (index < 0 || index >= list.size()) {
            return null;
        }
        return list.get(index);
    }

    private static float project(float[] point, float[] origin, float[] axis) {
        if (point == null || origin == null || axis == null) {
            return 0f;
        }
        return (point[0] - origin[0]) * axis[0]
                + (point[1] - origin[1]) * axis[1]
                + (point[2] - origin[2]) * axis[2];
    }

    /** USize and VSize. BuildRenderData divides by GetWidth and GetHeight. */
    private static TexSize textureSize(MapPackage map, int ref, String texture) {
        TexSize cached = SIZES.get(ref);
        if (cached != null) {
            return cached;
        }
        TexSize found = null;
        try {
            found = lookupSize(map, ref, 0);
        } catch (RuntimeException ex) {
            System.err.println(texture + " size: " + ex.getMessage());
        }
        if (found == null) {
            System.err.println(texture + " has no USize, using 128");
            found = new TexSize(128, 128);
        } else {
            System.err.println(texture + " " + found.u + "x" + found.v);
        }
        SIZES.put(ref, found);
        return found;
    }

    private static TexSize lookupSize(MapPackage map, int ref, int depth) {
        if (depth > 4 || ref == 0) {
            return null;
        }
        if (ref > 0) {
            if (ref > map.exports.size()) {
                return null;
            }
            return sizeOfExport(map, map.exports.get(ref - 1), depth);
        }
        if (-ref > map.imports.size()) {
            return null;
        }
        MapImport imp = map.imports.get(-ref - 1);
        String pkgName = packageName(map, imp);
        MapPackage pkg = openNamed(pkgName);
        if (pkg == null) {
            return null;
        }
        String object = imp.objectText == null ? "" : imp.objectText;
        int dot = object.lastIndexOf('.');
        String shortName = dot >= 0 ? object.substring(dot + 1) : object;
        MapExport exp = findExport(pkg, shortName);
        if (exp == null) {
            exp = findExport(pkg, object);
        }
        if (exp == null) {
            System.err.println("no export " + object + " in " + pkgName);
            int shown = 0;
            for (MapExport row : pkg.exports) {
                if (shown++ >= 20) {
                    break;
                }
                System.err.println("    " + HouseInspect.shortClass(row) + " " + pkg.nameText(row.objectName));
            }
            return null;
        }
        return sizeOfExport(pkg, exp, depth);
    }

    private static TexSize sizeOfExport(MapPackage pkg, MapExport exp, int depth) {
        int u = intProp(pkg, exp, "USize");
        int v = intProp(pkg, exp, "VSize");
        if (u > 0 && v > 0) {
            return new TexSize(u, v);
        }
        HouseInspect.ParsedObject parsed = HouseInspect.parseObject(pkg, exp);
        if (depth == 0) {
            System.err.println("  " + HouseInspect.shortClass(exp) + " " + pkg.nameText(exp.objectName)
                    + " props " + parsed.properties.size() + " USize=" + u + " VSize=" + v);
            int shown = 0;
            for (HouseInspect.Prop prop : parsed.properties) {
                if (shown++ >= 12) {
                    break;
                }
                System.err.println("    " + prop);
            }
        }
        for (HouseInspect.Prop prop : parsed.properties) {
            if (prop.objectRef == 0) {
                continue;
            }
            if (!isMaterialLink(prop.name)) {
                continue;
            }
            TexSize nested = lookupSize(pkg, prop.objectRef, depth + 1);
            if (nested != null) {
                return nested;
            }
        }
        return null;
    }

    private static boolean isMaterialLink(String name) {
        return "Diffuse".equals(name)
                || "Material".equals(name)
                || "Texture".equals(name)
                || "Opacity".equals(name)
                || "Specular".equals(name);
    }

    private static int intProp(MapPackage map, MapExport exp, String name) {
        HouseInspect.ParsedObject parsed = HouseInspect.parseObject(map, exp);
        for (HouseInspect.Prop prop : parsed.properties) {
            if (!name.equals(prop.name) || prop.size < 4 || prop.dataAt + 4 > exp.body.length) {
                continue;
            }
            int at = prop.dataAt;
            return (exp.body[at] & 0xFF)
                    | ((exp.body[at + 1] & 0xFF) << 8)
                    | ((exp.body[at + 2] & 0xFF) << 16)
                    | ((exp.body[at + 3] & 0xFF) << 24);
        }
        return -1;
    }

    private static String packageName(MapPackage map, MapImport imp) {
        MapImport cur = imp;
        for (int guard = 0; guard < 8 && cur.outerRef < 0 && -cur.outerRef <= map.imports.size(); guard++) {
            MapImport up = map.imports.get(-cur.outerRef - 1);
            String cls = up.classFullName == null ? "" : up.classFullName;
            int dot = cls.lastIndexOf('.');
            String shortCls = dot >= 0 ? cls.substring(dot + 1) : cls;
            if ("Package".equals(shortCls)) {
                return topLevelPackage(up.objectText);
            }
            cur = up;
        }
        return topLevelPackage(cur.objectText);
    }

    /** FX_E_T.WaterSurfaceShaderSet lives in FX_E_T.utx, not in a dotted file name. */
    private static String topLevelPackage(String name) {
        if (name == null) {
            return "";
        }
        int dot = name.indexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static MapPackage openNamed(String name) {
        if (name == null || name.isEmpty() || clientRoot == null) {
            return null;
        }
        if (OPENED.containsKey(name)) {
            return OPENED.get(name);
        }
        MapPackage pkg = null;
        Path file = findPackage(name);
        if (file != null) {
            try {
                byte[] source = Files.readAllBytes(file);
                PackageCrypt crypt = PackageCrypt.open(source, file.getFileName().toString());
                pkg = PackageReader.read(crypt.decode(source), file.getFileName().toString());
            } catch (Exception ex) {
                System.err.println(name + ": " + ex.getMessage());
            }
        } else {
            System.err.println("no package file for " + name);
        }
        OPENED.put(name, pkg);
        return pkg;
    }

    private static Path findPackage(String name) {
        String[] dirs = { "Textures", "SysTextures", "StaticMeshes" };
        String[] exts = { ".utx", ".usx" };
        for (String dir : dirs) {
            Path folder = clientRoot.resolve(dir);
            if (!Files.isDirectory(folder)) {
                continue;
            }
            for (String ext : exts) {
                Path direct = folder.resolve(name + ext);
                if (Files.isRegularFile(direct)) {
                    return direct;
                }
            }
            try (var files = Files.list(folder)) {
                Path match = files.filter(path -> {
                    String file = path.getFileName().toString();
                    int dot = file.lastIndexOf('.');
                    String stem = dot >= 0 ? file.substring(0, dot) : file;
                    return stem.equalsIgnoreCase(name);
                }).findFirst().orElse(null);
                if (match != null) {
                    return match;
                }
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    private static MapExport findExport(MapPackage pkg, String name) {
        MapExport fallback = null;
        for (MapExport exp : pkg.exports) {
            if (!name.equals(pkg.nameText(exp.objectName))) {
                continue;
            }
            String cls = HouseInspect.shortClass(exp);
            if ("Texture".equals(cls) || "Shader".equals(cls) || "FinalBlend".equals(cls)) {
                return exp;
            }
            if (fallback == null) {
                fallback = exp;
            }
        }
        return fallback;
    }

    private static final class TexSize {
        final int u;
        final int v;

        TexSize(int u, int v) {
            this.u = u;
            this.v = v;
        }
    }

    private static final class ModelBsp {
        final List<float[]> vectors = new ArrayList<>();
        final List<float[]> points = new ArrayList<>();
        final List<Node> nodes = new ArrayList<>();
        final List<Surf> surfs = new ArrayList<>();
        final List<Vert> verts = new ArrayList<>();
        String error;
    }

    private static final class Node {
        int iVertPool;
        int iSurf;
        int numVertices;
    }

    private static final class Surf {
        int material;
        int flags;
        int pBase;
        int vNormal;
        int textureU;
        int textureV;
    }

    private static final class Vert {
        int point;
        int side;
    }

    private static final class Box {
        final float minX;
        final float minY;
        final float minZ;
        final float maxX;
        final float maxY;
        final float maxZ;

        Box(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxY = maxY;
            this.maxZ = maxZ;
        }

        static Box from(String[] args) {
            return new Box(
                    Float.parseFloat(args[2]),
                    Float.parseFloat(args[3]),
                    Float.parseFloat(args[4]),
                    Float.parseFloat(args[5]),
                    Float.parseFloat(args[6]),
                    Float.parseFloat(args[7]));
        }

        boolean contains(float[] p) {
            return p[0] >= minX && p[0] <= maxX
                    && p[1] >= minY && p[1] <= maxY
                    && p[2] >= minZ && p[2] <= maxZ;
        }
    }
}
