package savemap.unr;

import savemap.HouseInspect;
import savemap.MapExport;
import savemap.MapImport;
import savemap.MapPackage;
import savemap.PackageCrypt;
import savemap.PackageReader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Resolves UTexture.AnimNext chains through the same client package folders as
 * the other square exporters. No texture pixels are decoded here: the JSON owns
 * source references and timing, while Unity imports the referenced bitmaps.
 */
public final class UnrTextureAnimations {
    private static final int MAX_FRAMES = 256;
    private final Path clientRoot;
    private final Map<String, LoadedPackage> packages = new HashMap<>();
    private final Set<String> missingPackages = new LinkedHashSet<>();
    private final Set<String> warnings = new LinkedHashSet<>();
    private int chains;
    private int frames;

    public UnrTextureAnimations(Path clientRoot) {
        this.clientRoot = clientRoot;
    }

    /** Direct SpriteEmitter Texture, or an explicitly overridden MeshEmitter Texture. */
    public List<Map<String, Object>> forTexture(MapPackage owner, Integer textureRef) {
        List<Map<String, Object>> result = new ArrayList<>();
        ObjectRef root = resolve(owner, textureRef);
        if (root != null) {
            addChain(result, 0, root);
        }
        return result;
    }

    /** Every direct UTexture in the authored StaticMesh Materials[i] order. */
    public List<Map<String, Object>> forStaticMesh(MapPackage owner, Integer meshRef) {
        List<Map<String, Object>> result = new ArrayList<>();
        ObjectRef mesh = resolve(owner, meshRef);
        if (mesh == null) {
            return result;
        }
        if (!"StaticMesh".equals(HouseInspect.shortClass(mesh.export))) {
            warn("not a StaticMesh: " + mesh.fullReference());
            return result;
        }

        UnrObjectProperties parsed = UnrPropertyReader.read(mesh.owner.map, mesh.export);
        UnrProperty materials = property(parsed, "Materials");
        if (materials == null) {
            return result;
        }
        if (!"TAGGED_STRUCTS".equals(materials.arrayKind)) {
            warn(mesh.fullReference() + " Materials was not decoded as tagged structs: "
                    + materials.arrayKind);
            return result;
        }

        for (int slot = 0; slot < materials.arrayElements.size(); slot++) {
            UnrProperty material = property(materials.arrayElements.get(slot), "Material");
            if (material == null || material.objectRef == null || material.objectRef == 0) {
                continue;
            }
            ObjectRef authored = resolve(mesh.owner.map, material.objectRef);
            if (authored == null) {
                warn(mesh.fullReference() + " Materials[" + slot + "] is unresolved");
                continue;
            }
            ObjectRef root = diffuseTexture(authored, 0);
            if (root != null) {
                addChain(result, slot, root);
            }
        }
        return result;
    }

    /**
     * Follow the single authored diffuse path Shader.Diffuse / Modifier.Material.
     * Multi-input Combiner leaves are deliberately not guessed. This covers map
     * materials such as Shader -> Texture with UTexture.AnimNext on the bitmap.
     */
    private ObjectRef diffuseTexture(ObjectRef material, int depth) {
        if ("Texture".equals(HouseInspect.shortClass(material.export))) {
            return material;
        }
        if (depth >= 16) {
            warn(material.fullReference() + " diffuse modifier chain is too deep");
            return null;
        }
        UnrObjectProperties properties = UnrPropertyReader.read(material.owner.map, material.export);
        UnrProperty next = property(properties, "Diffuse");
        if (next == null) {
            next = property(properties, "Material");
        }
        if (next == null || next.objectRef == null || next.objectRef == 0) {
            if (property(properties, "AnimNext") != null) {
                warn(material.fullReference() + " has non-Texture AnimNext; no unambiguous diffuse bitmap");
            }
            return null;
        }
        ObjectRef resolved = resolve(material.owner.map, next.objectRef);
        if (resolved == null) {
            warn(material.fullReference() + " diffuse reference is unresolved: "
                    + UnrPropertyReader.referenceText(material.owner.map, next.objectRef));
            return null;
        }
        return diffuseTexture(resolved, depth + 1);
    }

    public String summary() {
        return "textureAnimations=" + chains + " frames=" + frames + " warnings=" + warnings.size();
    }

    public void printWarnings() {
        for (String warning : warnings) {
            System.out.println("TEXTURE_ANIMATION_WARNING " + warning);
        }
    }

    private void addChain(List<Map<String, Object>> output, int slot, ObjectRef root) {
        if (!"Texture".equals(HouseInspect.shortClass(root.export))) {
            return;
        }
        UnrObjectProperties rootProperties = UnrPropertyReader.read(root.owner.map, root.export);
        if (property(rootProperties, "AnimNext") == null) {
            return;
        }

        List<String> chain = new ArrayList<>();
        Set<String> visited = new LinkedHashSet<>();
        ObjectRef current = root;
        boolean complete = true;
        for (int guard = 0; guard < MAX_FRAMES && current != null; guard++) {
            String key = current.key();
            if (!visited.add(key)) {
                // An explicit link to the root is the same loop as final AnimNext=None.
                // Any other cycle needs a LoopStartIndex contract and is not guessed here.
                if (!root.key().equals(key)) {
                    warn(root.fullReference() + " has a non-root AnimNext cycle");
                    complete = false;
                }
                current = null;
                break;
            }
            chain.add(current.fullReference());
            UnrObjectProperties properties = UnrPropertyReader.read(current.owner.map, current.export);
            UnrProperty next = property(properties, "AnimNext");
            if (next == null || next.objectRef == null || next.objectRef == 0) {
                current = null;
                break;
            }
            ObjectRef resolved = resolve(current.owner.map, next.objectRef);
            if (resolved == null) {
                warn(current.fullReference() + " AnimNext is unresolved: "
                        + UnrPropertyReader.referenceText(current.owner.map, next.objectRef));
                complete = false;
                break;
            }
            if (!"Texture".equals(HouseInspect.shortClass(resolved.export))) {
                warn(current.fullReference() + " AnimNext is not a Texture: "
                        + resolved.export.classFullName);
                complete = false;
                break;
            }
            current = resolved;
            if (guard + 1 == MAX_FRAMES) {
                warn(root.fullReference() + " exceeds " + MAX_FRAMES + " AnimNext frames");
                complete = false;
            }
        }
        if (!complete || chain.size() < 2) {
            return;
        }

        int totalFrameNum = integer(rootProperties, "TotalFrameNum", chain.size());
        if (totalFrameNum != chain.size()) {
            warn(root.fullReference() + " TotalFrameNum=" + totalFrameNum
                    + " but resolved frames=" + chain.size());
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("SlotIndex", slot);
        row.put("RootTextureReference", root.fullReference());
        row.put("Frames", chain);
        row.put("MinFrameRate", number(rootProperties, "MinFrameRate", 0f));
        row.put("MaxFrameRate", number(rootProperties, "MaxFrameRate", 0f));
        row.put("TotalFrameNum", totalFrameNum);
        row.put("PrimeCount", integer(rootProperties, "PrimeCount", 0));
        row.put("OneTimeAnimLoop", bool(rootProperties, "OneTimeAnimLoop", false));
        output.add(row);
        chains++;
        frames += chain.size();
    }

    private ObjectRef resolve(MapPackage owner, Integer ref) {
        if (owner == null || ref == null || ref == 0) {
            return null;
        }
        if (ref > 0) {
            if (ref > owner.exports.size()) {
                warn(owner.sourceName + " has invalid export ref " + ref);
                return null;
            }
            return new ObjectRef(new LoadedPackage(owner, null), owner.exports.get(ref - 1));
        }
        int importIndex = -ref - 1;
        if (importIndex >= owner.imports.size()) {
            warn(owner.sourceName + " has invalid import ref " + ref);
            return null;
        }

        MapImport imported = owner.imports.get(importIndex);
        String packageName = packageName(owner, imported);
        LoadedPackage pkg = openPackage(packageName);
        String wanted = imported.objectText;
        String withoutPackage = wanted;
        String prefix = packageName + ".";
        if (withoutPackage.regionMatches(true, 0, prefix, 0, prefix.length())) {
            withoutPackage = withoutPackage.substring(prefix.length());
        }
        if (pkg != null) {
            for (MapExport candidate : pkg.map.exports) {
                String actual = candidate.objectText == null
                        ? pkg.map.nameText(candidate.objectName) : candidate.objectText;
                if (actual.equalsIgnoreCase(wanted) || actual.equalsIgnoreCase(withoutPackage)) {
                    return new ObjectRef(pkg, candidate);
                }
            }
            warn(packageName + " has no export " + wanted);
            return null;
        }

        // High Elf consolidates some legacy qualified UTX references into the
        // containing package (WaterSurfaceSet.waterfall001 -> FX_E_T.utx).
        // UModel resolves the same bitmap there; retain the actual package in JSON.
        String shortName = wanted.substring(wanted.lastIndexOf('.') + 1);
        for (MapExport candidate : owner.exports) {
            String actual = candidate.objectText == null
                    ? owner.nameText(candidate.objectName) : candidate.objectText;
            if (actual.equalsIgnoreCase(wanted) || actual.equalsIgnoreCase(withoutPackage)
                    || actual.equalsIgnoreCase(shortName)) {
                return new ObjectRef(new LoadedPackage(owner, null), candidate);
            }
        }
        return null;
    }

    private LoadedPackage openPackage(String packageName) {
        if (packageName == null || packageName.isEmpty() || clientRoot == null) {
            return null;
        }
        String key = packageName.toLowerCase(Locale.ROOT);
        if (packages.containsKey(key)) {
            return packages.get(key);
        }
        Path file = findPackage(packageName);
        LoadedPackage loaded = null;
        if (file != null) {
            try {
                byte[] source = Files.readAllBytes(file);
                PackageCrypt crypt = PackageCrypt.open(source, file.getFileName().toString());
                loaded = new LoadedPackage(PackageReader.read(
                        crypt.decode(source), file.getFileName().toString()), file);
            } catch (Exception ex) {
                warn(packageName + ": " + ex.getMessage());
            }
        } else if (missingPackages.add(key)) {
            warn("no client package for " + packageName);
        }
        packages.put(key, loaded);
        return loaded;
    }

    private Path findPackage(String packageName) {
        String[] directories = {"Textures", "SysTextures", "StaticMeshes"};
        String[] extensions = {".utx", ".usx"};
        for (String directory : directories) {
            Path folder = clientRoot.resolve(directory);
            if (!Files.isDirectory(folder)) {
                continue;
            }
            for (String extension : extensions) {
                Path direct = folder.resolve(packageName + extension);
                if (Files.isRegularFile(direct)) {
                    return direct;
                }
            }
            try (var files = Files.list(folder)) {
                Path match = files.filter(path -> {
                    String file = path.getFileName().toString();
                    int dot = file.lastIndexOf('.');
                    String stem = dot >= 0 ? file.substring(0, dot) : file;
                    return stem.equalsIgnoreCase(packageName);
                }).findFirst().orElse(null);
                if (match != null) {
                    return match;
                }
            } catch (Exception ex) {
                warn("cannot scan " + folder + ": " + ex.getMessage());
            }
        }
        return null;
    }

    /** Same nearest-Package-outer rule as BspSurface's material resolver. */
    private static String packageName(MapPackage map, MapImport imported) {
        MapImport current = imported;
        for (int guard = 0; guard < 8 && current.outerRef < 0
                && -current.outerRef <= map.imports.size(); guard++) {
            MapImport outer = map.imports.get(-current.outerRef - 1);
            String cls = outer.classFullName == null ? "" : outer.classFullName;
            int dot = cls.lastIndexOf('.');
            String shortClass = dot >= 0 ? cls.substring(dot + 1) : cls;
            if ("Package".equals(shortClass)) {
                return topLevelPackage(outer.objectText);
            }
            current = outer;
        }
        return topLevelPackage(current.objectText);
    }

    private static String topLevelPackage(String name) {
        if (name == null) {
            return "";
        }
        int dot = name.indexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static UnrProperty property(UnrObjectProperties properties, String name) {
        for (UnrProperty property : properties.properties) {
            if (name.equals(property.name)) {
                return property;
            }
        }
        return null;
    }

    private static float number(UnrObjectProperties properties, String name, float fallback) {
        UnrProperty property = property(properties, name);
        return property == null || property.numericValue == null
                ? fallback : property.numericValue.floatValue();
    }

    private static int integer(UnrObjectProperties properties, String name, int fallback) {
        return Math.round(number(properties, name, fallback));
    }

    private static boolean bool(UnrObjectProperties properties, String name, boolean fallback) {
        UnrProperty property = property(properties, name);
        return property == null || property.boolValue == null ? fallback : property.boolValue;
    }

    private void warn(String text) {
        warnings.add(text);
    }

    private static final class LoadedPackage {
        final MapPackage map;
        final Path file;

        LoadedPackage(MapPackage map, Path file) {
            this.map = map;
            this.file = file;
        }

        String packageName() {
            if (file != null) {
                String name = file.getFileName().toString();
                int dot = name.lastIndexOf('.');
                return dot >= 0 ? name.substring(0, dot) : name;
            }
            String name = map.sourceName == null ? "" : map.sourceName;
            int dot = name.lastIndexOf('.');
            return dot >= 0 ? name.substring(0, dot) : name;
        }
    }

    private static final class ObjectRef {
        final LoadedPackage owner;
        final MapExport export;

        ObjectRef(LoadedPackage owner, MapExport export) {
            this.owner = owner;
            this.export = export;
        }

        String key() {
            return owner.packageName().toLowerCase(Locale.ROOT) + "#" + (export.index + 1);
        }

        String fullReference() {
            // The resolved owner is authoritative. export.objectText can retain an
            // obsolete qualified outer (WaterSurfaceSet.waterfall001) after High Elf
            // consolidated the bitmap into FX_E_T. Unity assets use the export's
            // actual short objectName, so never carry that stale outer into JSON.
            String object = owner.map.nameText(export.objectName);
            if (object == null || object.isEmpty()) {
                object = export.objectText;
                int dot = object == null ? -1 : object.lastIndexOf('.');
                if (dot >= 0) {
                    object = object.substring(dot + 1);
                }
            }
            String pkg = owner.packageName();
            return pkg.isEmpty() ? object : pkg + "." + object;
        }
    }
}
