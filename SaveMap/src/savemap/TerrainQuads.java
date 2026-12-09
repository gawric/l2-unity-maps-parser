package savemap;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Locale;

/**
 * Terrain hole for one square. ATerrainInfo stores QuadVisibilityBitmap,
 * one bit per quad. UTerrainSector::TriangulateLayer skips a quad whose bit is 0,
 * and LineCheckWithQuad does not hit it. The height of a drawn vertex stays
 * the heightmap value.
 *
 *   java -cp SaveMap/out savemap.TerrainQuads map.unr out.json
 */
public final class TerrainQuads {
    private TerrainQuads() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            throw new IllegalArgumentException("usage: TerrainQuads <map.unr> <out.json>");
        }
        write(Path.of(args[0]), Path.of(args[1]));
    }

    public static void write(Path mapFile, Path outFile) throws Exception {
        write(mapFile, outFile, null);
    }

    public static void write(Path mapFile, Path outFile, Path clientRoot) throws Exception {
        byte[] source = Files.readAllBytes(mapFile);
        PackageCrypt crypt = PackageCrypt.open(source, mapFile.getFileName().toString());
        MapPackage map = PackageReader.read(crypt.decode(source), mapFile.getFileName().toString());
        MapExport terrain = null;
        for (MapExport export : map.exports) {
            if ("TerrainInfo".equals(HouseInspect.shortClass(export))) {
                terrain = export;
                break;
            }
        }
        if (terrain == null) {
            throw new IllegalStateException("no TerrainInfo");
        }
        HouseInspect.ParsedObject parsed = HouseInspect.parseObject(map, terrain);
        HouseInspect.Prop bitmap = find(parsed, "QuadVisibilityBitmap");
        HouseInspect.Prop terrainMap = find(parsed, "TerrainMap");
        if (bitmap == null || terrainMap == null) {
            throw new IllegalStateException("TerrainInfo has no visibility bitmap");
        }
        Bytes bitsIn = new Bytes(terrain.body);
        bitsIn.pos = bitmap.dataAt;
        int words = bitsIn.compact();
        if (words <= 0 || bitsIn.pos + words * 4 > bitmap.dataAt + bitmap.size) {
            throw new IllegalStateException("visibility words " + words);
        }
        byte[] bits = bitsIn.take(words * 4);
        TerrainModel.Info info = TerrainModel.readInfo(map, terrain);
        int quadsX = info.mapGridX;
        int quadsY = info.mapGridY;
        if (bits.length * 8 != quadsX * quadsY) {
            throw new IllegalStateException("visibility " + (bits.length * 8) + " bits, grid " + quadsX + "x" + quadsY);
        }

        if (clientRoot == null) {
            Path mapsDir = mapFile.getParent();
            clientRoot = mapsDir == null ? null : mapsDir.getParent();
        }
        if (clientRoot == null) {
            throw new IllegalStateException("map is not inside a client Maps folder");
        }
        MapImport imported = map.imports.get(-terrainMap.objectRef - 1);
        String textureName = imported.objectText;
        int nameDot = textureName.lastIndexOf('.');
        if (nameDot >= 0 && nameDot + 1 < textureName.length()) {
            textureName = textureName.substring(nameDot + 1);
        }
        String packageName = packageName(map, imported);
        Path textureFile = clientRoot.resolve("Textures").resolve(packageName + ".utx");
        if (!Files.isRegularFile(textureFile)) {
            throw new IllegalStateException("height package is missing: " + textureFile);
        }
        byte[] textureBytes = Files.readAllBytes(textureFile);
        PackageCrypt textureCrypt = PackageCrypt.open(textureBytes, textureFile.getFileName().toString());
        MapPackage textures = PackageReader.read(textureCrypt.decode(textureBytes), textureFile.getFileName().toString());
        HeightModel.Field field = HeightModel.readNamed(textures, info, textureName);
        int verticesX = quadsX + 1;
        int verticesY = quadsY + 1;
        ByteBuffer positions = ByteBuffer.allocate(verticesX * verticesY * 12).order(ByteOrder.LITTLE_ENDIAN);
        for (int y = 0; y < verticesY; y++) {
            for (int x = 0; x < verticesX; x++) {
                HeightModel.Vec world = HeightModel.heightmapToWorld(field, x, y, HeightModel.sample(field, x, y));
                positions.putFloat(world.y / HeightModel.UU_PER_METER);
                positions.putFloat(world.z / HeightModel.UU_PER_METER);
                positions.putFloat(world.x / HeightModel.UU_PER_METER);
            }
        }
        int hidden = 0;
        int temple = 0;
        for (int y = 0; y < quadsY; y++) {
            for (int x = 0; x < quadsX; x++) {
                int index = y * quadsX + x;
                if ((bits[index >> 3] & (1 << (index & 7))) != 0) {
                    continue;
                }
                hidden++;
                if (x >= 176 && x <= 269 && y >= 61 && y <= 115) {
                    temple++;
                }
            }
        }
        HeightModel.Vec sample = HeightModel.heightmapToWorld(field, 200, 90, HeightModel.sample(field, 200, 90));
        String json = "{\n"
                + "  \"kind\": \"terrain\",\n"
                + "  \"quadsX\": " + quadsX + ",\n"
                + "  \"quadsY\": " + quadsY + ",\n"
                + "  \"visible\": \"" + Base64.getEncoder().encodeToString(bits) + "\",\n"
                + "  \"positions\": \"" + Base64.getEncoder().encodeToString(positions.array()) + "\"\n"
                + "}\n";
        if (outFile.getParent() != null) {
            Files.createDirectories(outFile.getParent());
        }
        Files.writeString(outFile, json);
        System.out.printf(Locale.US,
                "terrain quads=%dx%d vertices=%dx%d heightTex=%dx%d hidden=%d templeHole=%d sampleUE=%.1f %.1f %.1f height=%s file=%s%n",
                quadsX, quadsY, verticesX, verticesY, field.mip.width, field.mip.height,
                hidden, temple, sample.x, sample.y, sample.z, imported.objectText, outFile);
    }

    private static HouseInspect.Prop find(HouseInspect.ParsedObject parsed, String name) {
        for (HouseInspect.Prop prop : parsed.properties) {
            if (name.equals(prop.name)) {
                return prop;
            }
        }
        return null;
    }

    private static String packageName(MapPackage map, MapImport imp) {
        MapImport cur = imp;
        for (int guard = 0; guard < 8 && cur.outerRef < 0 && -cur.outerRef <= map.imports.size(); guard++) {
            cur = map.imports.get(-cur.outerRef - 1);
        }
        String name = cur.objectText == null ? "" : cur.objectText;
        int dot = name.indexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
