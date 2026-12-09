package savemap;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Terrain paint for one square. Each TerrainLayer is a color texture,
 * an AlphaMap, and the scale that becomes the shader UV.
 * Layer 0 is the opaque base. Later layers are drawn by their mask.
 *
 *   java -cp SaveMap/out savemap.TerrainLayers map.unr out.json texturesDir
 */
public final class TerrainLayers {
    private TerrainLayers() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3) {
            throw new IllegalArgumentException("usage: TerrainLayers <map.unr> <out.json> <texturesDir>");
        }
        write(Path.of(args[0]), Path.of(args[1]), Path.of(args[2]));
    }

    public static void write(Path mapFile, Path jsonFile, Path texturesDir) throws Exception {
        write(mapFile, jsonFile, texturesDir, null);
    }

    public static void write(Path mapFile, Path jsonFile, Path texturesDir, Path clientRoot) throws Exception {
        byte[] source = Files.readAllBytes(mapFile);
        PackageCrypt crypt = PackageCrypt.open(source, mapFile.getFileName().toString());
        MapPackage map = PackageReader.read(crypt.decode(source), mapFile.getFileName().toString());
        BspSurface.useMap(mapFile, clientRoot);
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
        StringBuilder json = new StringBuilder();
        json.append("{\n  \"kind\": \"terrainLayers\",\n  \"tileUu\": 128,\n  \"layers\": [\n");
        List<String> missing = new ArrayList<>();
        boolean first = true;
        int count = 0;
        for (HouseInspect.Prop prop : parsed.properties) {
            if (!"Layers".equals(prop.name)) {
                continue;
            }
            List<Field> fields = fields(map, terrain.body, prop.dataAt, prop.size);
            Field texture = ref(fields, "Texture");
            if (texture == null) {
                continue;
            }
            int index = prop.array ? prop.arrayIndex : 0;
            float u = number(terrain.body, fields, "UScale", 1f);
            float v = number(terrain.body, fields, "VScale", u);
            float uPan = number(terrain.body, fields, "UPan", 0f);
            float vPan = number(terrain.body, fields, "VPan", 0f);
            if (Math.abs(u) < 1e-4f) {
                u = 1f;
            }
            if (Math.abs(v) < 1e-4f) {
                v = 1f;
            }
            Field mask = index == 0 ? null : ref(fields, "AlphaMap");
            if (!first) {
                json.append(",\n");
            }
            first = false;
            json.append(String.format(Locale.US,
                    "    {\"index\": %d, \"texture\": \"%s\", \"mask\": \"%s\", "
                            + "\"u\": %.6f, \"v\": %.6f, \"panU\": %.6f, \"panV\": %.6f}",
                    index, asset(texturesDir, map, texture, missing),
                    mask == null ? "" : asset(texturesDir, map, mask, missing),
                    u, v, uPan, vPan));
            count++;
        }
        json.append("\n  ]\n}\n");
        if (jsonFile.getParent() != null) {
            Files.createDirectories(jsonFile.getParent());
        }
        Files.writeString(jsonFile, json.toString());
        System.out.println("terrain layers=" + count + " file=" + jsonFile);
        for (String path : missing) {
            System.out.println("terrain texture is not in the Unity folder yet: " + path);
        }
    }

    private static String asset(Path texturesDir, MapPackage map, Field field, List<String> missing) {
        BspSurface.TextureMapping mapping = BspSurface.textureMapping(map, field.objectRef);
        String packageName = mapping.packageName();
        String textureName = mapping.name();
        if (packageName == null || packageName.isEmpty() || textureName == null || textureName.isEmpty()) {
            throw new IllegalStateException("cannot resolve Terrain material: " + field.text);
        }
        String folder = packageName;
        if (texturesDir != null && Files.isDirectory(texturesDir)) {
            try (var children = Files.list(texturesDir)) {
                folder = children
                        .filter(path -> path.getFileName().toString().equalsIgnoreCase(packageName))
                        .map(path -> path.getFileName().toString())
                        .findFirst()
                        .orElse(packageName);
            } catch (Exception ex) {
                throw new IllegalStateException("textures " + texturesDir, ex);
            }
            Path png = texturesDir.resolve(folder).resolve(textureName + ".png");
            if (!Files.isRegularFile(png)) {
                missing.add(png.toString());
            }
        }
        return "Assets/Resources/Data/Textures/" + folder + "/" + textureName + ".png";
    }

    private static Field ref(List<Field> fields, String name) {
        for (Field field : fields) {
            if (name.equals(field.name) && (field.type == 5 || field.type == 8) && field.objectRef != 0) {
                return field;
            }
        }
        return null;
    }

    private static float number(byte[] body, List<Field> fields, String name, float fallback) {
        for (Field field : fields) {
            if (name.equals(field.name) && field.type == 4) {
                return f(body, field.dataAt);
            }
        }
        return fallback;
    }

    private static List<Field> fields(MapPackage map, byte[] body, int at, int size) {
        Bytes in = new Bytes(body);
        in.pos = at;
        int end = at + size;
        int none = HouseInspect.nameIndex(map, "None");
        List<Field> fields = new ArrayList<>();
        while (in.pos < end) {
            int name = in.compact();
            if (name == none) {
                break;
            }
            Field field = new Field();
            field.name = map.nameText(name);
            int info = in.u8();
            field.type = info & 0x0F;
            int sizeType = (info >> 4) & 0x07;
            field.array = (info & 0x80) != 0;
            if (field.type == 10) {
                in.compact();
            }
            field.size = readSize(sizeType, in);
            if (field.array && field.type != 3) {
                field.arrayIndex = in.compact();
            }
            field.dataAt = in.pos;
            if (field.type == 5 || field.type == 8) {
                int mark = in.pos;
                field.objectRef = in.compact();
                field.text = HouseInspect.refText(map, field.objectRef);
                if (in.pos - mark != field.size && field.size > 0) {
                    in.pos = mark + field.size;
                }
            } else if (field.size > 0) {
                in.pos += field.size;
            }
            fields.add(field);
        }
        return fields;
    }

    private static int readSize(int sizeType, Bytes in) {
        return switch (sizeType) {
            case 0 -> 1;
            case 1 -> 2;
            case 2 -> 4;
            case 3 -> 12;
            case 4 -> 16;
            case 5 -> in.u8();
            case 6 -> in.u16();
            case 7 -> in.i32();
            default -> 0;
        };
    }

    private static float f(byte[] body, int at) {
        return Float.intBitsToFloat((body[at] & 0xFF) | ((body[at + 1] & 0xFF) << 8)
                | ((body[at + 2] & 0xFF) << 16) | ((body[at + 3] & 0xFF) << 24));
    }

    private static final class Field {
        String name;
        String text;
        int type;
        int size;
        boolean array;
        int arrayIndex;
        int dataAt;
        int objectRef;
    }
}
