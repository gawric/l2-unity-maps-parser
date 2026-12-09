package savemap.square;

import savemap.MapExport;
import savemap.MapName;
import savemap.MapPackage;
import savemap.PackageCrypt;
import savemap.PackageReader;
import savemap.unr.UnrJson;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * UModel flattens StaticMesh groups and overwrites same-named PSKX files.
 * Give only colliding exports deterministic Group__Mesh names in the temporary
 * package copy. Actor JSON keeps both the original full name and this asset name.
 */
public final class StaticMeshAliases {
    private StaticMeshAliases() {
    }

    /** Adds sourceMesh/assetMesh to actors and writes the temporary-package alias table. */
    public static void annotateActors(List<Map<String, Object>> actors, Path clientRoot, Path out)
            throws Exception {
        Map<String, List<Map<String, Object>>> byPackage = new LinkedHashMap<>();
        for (Map<String, Object> actor : actors) {
            byPackage.computeIfAbsent((String) actor.get("package"), key -> new ArrayList<>()).add(actor);
            actor.put("assetMesh", actor.get("mesh"));
        }
        List<Map<String, Object>> manifest = new ArrayList<>();
        java.util.Set<String> manifested = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if (clientRoot != null) {
            for (Map.Entry<String, List<Map<String, Object>>> entry : byPackage.entrySet()) {
                String packageName = entry.getKey();
                Path file = clientRoot.resolve("StaticMeshes").resolve(packageName + ".usx");
                MapPackage map = readPackage(file);
                Map<String, String> aliases = aliases(map, packageName);
                Map<String, String> known = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                for (MapExport export : map.exports) {
                    if (isStaticMesh(export)) {
                        known.put(fullName(map, packageName, export), map.nameText(export.objectName));
                    }
                }
                for (Map<String, Object> actor : entry.getValue()) {
                    String source = (String) actor.get("sourceMesh");
                    String shortName = known.get(source);
                    if (shortName == null) {
                        throw new IllegalStateException("StaticMesh is not an export of " + file + ": " + source);
                    }
                    String alias = aliases.get(source);
                    actor.put("assetMesh", alias == null ? shortName : alias);
                    if (alias != null && manifested.add(source)) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("package", packageName);
                        row.put("sourceMesh", source);
                        row.put("assetMesh", alias);
                        manifest.add(row);
                    }
                }
            }
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("kind", "staticMeshAssets");
        root.put("format", 1);
        root.put("meshes", manifest);
        UnrJson.write(out.resolve("static-mesh-assets.json"), root);
    }

    /** Renames collisions in a decoded temporary USX; returns the number of renamed objects. */
    public static int rewritePackage(Path file) throws Exception {
        MapPackage map = readPackage(file);
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String packageName = dot >= 0 ? name.substring(0, dot) : name;
        Map<String, String> aliases = aliases(map, packageName);
        if (aliases.isEmpty()) {
            return 0;
        }
        for (MapExport export : map.exports) {
            String alias = aliases.get(fullName(map, packageName, export));
            if (alias != null) {
                export.objectName = addName(map, alias, export.objectName);
            }
        }
        // USX may place export bodies after the export table. Do not repack its sections:
        // append replacement name/export tables and leave every body offset unchanged.
        byte[] decoded = Files.readAllBytes(file);
        ByteArrayOutputStream names = new ByteArrayOutputStream();
        for (MapName row : map.names) {
            names.writeBytes(row.raw);
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.writeBytes(decoded);
        int nameOffset = output.size();
        output.writeBytes(names.toByteArray());
        int exportOffset = output.size();
        for (MapExport export : map.exports) {
            writeCompact(output, export.classRef);
            writeCompact(output, export.superRef);
            writeI32(output, export.outerRef);
            writeCompact(output, export.objectName);
            writeI32(output, export.objectFlags);
            writeCompact(output, export.serialSize);
            writeCompact(output, export.serialOffset);
        }
        byte[] bytes = output.toByteArray();
        writeI32(bytes, 0x0C, map.names.size());
        writeI32(bytes, 0x10, nameOffset);
        writeI32(bytes, 0x18, exportOffset);
        int generation = 0x38 + (map.header.generations.size() - 1) * 8 + 4;
        writeI32(bytes, generation, map.names.size());
        Files.write(file, bytes);
        return aliases.size();
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("usage: StaticMeshAliases <decoded-temporary.usx>");
        }
        System.out.println("renamed=" + rewritePackage(Path.of(args[0])));
    }

    private static Map<String, String> aliases(MapPackage map, String packageName) {
        Map<String, List<MapExport>> byShortName = new LinkedHashMap<>();
        for (MapExport export : map.exports) {
            if (isStaticMesh(export)) {
                byShortName.computeIfAbsent(map.nameText(export.objectName).toLowerCase(Locale.ROOT),
                        key -> new ArrayList<>()).add(export);
            }
        }
        Map<String, String> result = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (List<MapExport> collisions : byShortName.values()) {
            if (collisions.size() < 2) {
                continue;
            }
            for (MapExport export : collisions) {
                String full = fullName(map, packageName, export);
                String relative = full.substring(packageName.length() + 1);
                String base = relative.replace(".", "__");
                String alias = base;
                int suffix = 2;
                while (nameIndex(map, alias) >= 0) {
                    alias = base + "_" + suffix++;
                }
                // Reserve this alias for a possible later collision in the same package.
                addName(map, alias, export.objectName);
                result.put(full, alias);
            }
        }
        return result;
    }

    private static MapPackage readPackage(Path file) throws Exception {
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("USX not found: " + file);
        }
        byte[] bytes = Files.readAllBytes(file);
        PackageCrypt crypt = PackageCrypt.open(bytes, file.getFileName().toString());
        return PackageReader.read(crypt.decode(bytes), file.getFileName().toString());
    }

    private static boolean isStaticMesh(MapExport export) {
        return export.classFullName != null && export.classFullName.endsWith(".StaticMesh");
    }

    private static String fullName(MapPackage map, String packageName, MapExport export) {
        return packageName + "." + export.objectText;
    }

    private static int nameIndex(MapPackage map, String text) {
        for (MapName name : map.names) {
            if (name.text.equalsIgnoreCase(text)) {
                return name.index;
            }
        }
        return -1;
    }

    private static int addName(MapPackage map, String text, int flagsFrom) {
        int existing = nameIndex(map, text);
        if (existing >= 0) {
            return existing;
        }
        MapName name = new MapName();
        name.index = map.names.size();
        name.text = text;
        name.flags = map.names.get(flagsFrom).flags;
        byte[] chars = text.getBytes(StandardCharsets.US_ASCII);
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        writeCompact(raw, chars.length + 1);
        raw.writeBytes(chars);
        raw.write(0);
        writeI32(raw, name.flags);
        name.raw = raw.toByteArray();
        map.names.add(name);
        return name.index;
    }

    private static void writeCompact(ByteArrayOutputStream out, int value) {
        boolean negative = value < 0;
        int magnitude = negative ? -value : value;
        int first = magnitude & 0x3F;
        if (negative) {
            first |= 0x80;
        }
        int rest = magnitude >>> 6;
        if (rest == 0) {
            out.write(first);
            return;
        }
        out.write(first | 0x40);
        while (rest != 0) {
            int piece = rest & 0x7F;
            rest >>>= 7;
            if (rest != 0) {
                piece |= 0x80;
            }
            out.write(piece);
        }
    }

    private static void writeI32(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 24) & 0xFF);
    }

    private static void writeI32(byte[] out, int offset, int value) {
        out[offset] = (byte) value;
        out[offset + 1] = (byte) (value >>> 8);
        out[offset + 2] = (byte) (value >>> 16);
        out[offset + 3] = (byte) (value >>> 24);
    }
}
