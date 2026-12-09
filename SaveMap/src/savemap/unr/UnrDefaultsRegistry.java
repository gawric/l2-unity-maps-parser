package savemap.unr;

import savemap.MapExport;
import savemap.MapImport;
import savemap.MapPackage;
import savemap.PackageCrypt;
import savemap.PackageReader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * High Elf tagged class-default registry with cross-package inheritance.
 *
 * A metadata-valid suffix is evidence of a tagged default block, not a claim
 * that the preceding native UClass fields have already been decoded. Missing
 * values are therefore unresolved native defaults, never implicit zero/false.
 */
public final class UnrDefaultsRegistry {
    private final List<PackageModel> packages = new ArrayList<>();
    private final Map<String, ClassNode> classes = new LinkedHashMap<>();
    private final Set<String> requestedClasses = new LinkedHashSet<>();

    private UnrDefaultsRegistry() {
    }

    /** Load .u files or all .u files directly inside the supplied directories. */
    public static UnrDefaultsRegistry load(List<Path> inputs) throws IOException {
        UnrDefaultsRegistry result = new UnrDefaultsRegistry();
        for (Path input : expand(inputs)) {
            byte[] source = Files.readAllBytes(input);
            PackageCrypt crypt = PackageCrypt.open(source, input.getFileName().toString());
            MapPackage map = PackageReader.read(crypt.decode(source), input.getFileName().toString());
            PackageModel model = new PackageModel(input, source, map);
            result.packages.add(model);
            for (MapExport row : map.exports) {
                // UClass exports are top-level and classless (classRef == 0) in this build.
                if (row.outerRef == 0 && row.classRef == 0) {
                    ClassNode node = new ClassNode(result, model, row);
                    model.classesByRef.put(row.index + 1, node);
                    result.classes.putIfAbsent(node.key, node);
                }
            }
        }
        return result;
    }

    public void requireCompatible(MapPackage map) {
        for (PackageModel model : packages) {
            // Старые UNR загружаются тем же клиентом с более новыми Core.u/Engine.u.
            // Tagged defaults берутся именно из загруженных классов клиента, поэтому
            // такой пакет допустим; обратная ситуация может не описать новые поля карты.
            if (model.map.header.version < map.header.version
                    || model.map.header.licensee < map.header.licensee) {
                throw new IllegalArgumentException("defaults package is older than map: "
                        + model.path + " is " + model.map.header.version + "/"
                        + model.map.header.licensee + ", map is " + map.header.version + "/"
                        + map.header.licensee);
            }
        }
    }

    /** Resolve every inherited metadata property; explicit map values always win. */
    public ObjectResolution resolve(String className, List<UnrProperty> serialized) {
        requestedClasses.add(className);
        ClassNode node = classes.get(key(className));
        ObjectResolution result = new ObjectResolution(className, node != null);
        Map<String, List<UnrProperty>> explicit = groupProperties(serialized);
        if (node == null) {
            for (Map.Entry<String, List<UnrProperty>> entry : explicit.entrySet()) {
                List<UnrProperty> occurrences = entry.getValue();
                PropertyResolution property = new PropertyResolution(occurrences.get(0).name,
                        occurrences.get(0).typeName(), null, "CLASS_NOT_FOUND");
                property.status = "SERIALIZED_MAP";
                for (UnrProperty occurrence : occurrences) {
                    property.serializedOrdinals.add(occurrence.ordinal);
                }
                result.properties.add(property);
            }
            return result;
        }

        Set<String> emitted = new LinkedHashSet<>();
        for (MetadataProperty metadata : node.inheritedMetadata().values()) {
            String propertyKey = key(metadata.name);
            List<UnrProperty> occurrences = explicit.get(propertyKey);
            PropertyResolution property = new PropertyResolution(metadata.name, metadata.type,
                    metadata.declaringClass.name, occurrences == null || occurrences.isEmpty()
                    ? "OMITTED" : "SERIALIZED_MAP");
            if (occurrences != null && !occurrences.isEmpty()) {
                property.status = "SERIALIZED_MAP";
                for (UnrProperty occurrence : occurrences) {
                    property.serializedOrdinals.add(occurrence.ordinal);
                }
            } else {
                DefaultAssignment assignment = node.findDefault(metadata.name);
                if (assignment == null) {
                    property.status = "UNRESOLVED_NATIVE_DEFAULT";
                } else {
                    property.status = "TAGGED_CLASS_DEFAULT";
                    property.defaultAssignment = assignment;
                }
            }
            result.properties.add(property);
            emitted.add(propertyKey);
        }
        for (Map.Entry<String, List<UnrProperty>> entry : explicit.entrySet()) {
            if (emitted.contains(entry.getKey())) {
                continue;
            }
            List<UnrProperty> occurrences = entry.getValue();
            PropertyResolution property = new PropertyResolution(occurrences.get(0).name,
                    occurrences.get(0).typeName(), null, "PROPERTY_METADATA_NOT_FOUND");
            property.status = "SERIALIZED_MAP";
            for (UnrProperty occurrence : occurrences) {
                property.serializedOrdinals.add(occurrence.ordinal);
            }
            result.properties.add(property);
        }
        return result;
    }

    /** Machine-readable catalog of packages and map-used classes plus ancestors. */
    public Map<String, Object> report() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schema", "high-elf-tagged-class-defaults-v1");
        result.put("status", "PARTIAL_TAGGED_DEFAULTS_NATIVE_DEFAULTS_UNRESOLVED");
        result.put("selectionRule", "Earliest suffix whose tags match inherited Core property metadata and whose None ends exactly at class-body end.");
        result.put("limitations", List.of(
                "The native UClass prefix is retained raw; its layout and UClass::Serialize ASM proof are not yet established.",
                "Tagged defaults do not cover values assigned only by native C++ constructors.",
                "Object references in defaults belong to the defaults package, not to the map graph.",
                "UNRESOLVED_NATIVE_DEFAULT means unknown, not zero, false, null, or engine-inapplicable."));
        List<Map<String, Object>> packageRows = new ArrayList<>();
        for (PackageModel model : packages) {
            packageRows.add(model.report());
        }
        result.put("packages", packageRows);

        Set<ClassNode> reportable = new LinkedHashSet<>();
        for (String requested : new TreeSet<>(requestedClasses)) {
            ClassNode node = classes.get(key(requested));
            if (node != null) {
                addWithAncestors(node, reportable);
            }
        }
        List<Map<String, Object>> classRows = new ArrayList<>();
        for (ClassNode node : reportable) {
            classRows.add(node.report());
        }
        result.put("classes", classRows);
        List<String> missing = new ArrayList<>();
        for (String requested : new TreeSet<>(requestedClasses)) {
            if (!classes.containsKey(key(requested))) {
                missing.add(requested);
            }
        }
        result.put("classesNotFound", missing);
        return result;
    }

    private static void addWithAncestors(ClassNode node, Set<ClassNode> output) {
        if (!output.add(node)) {
            return;
        }
        ClassNode parent = node.parent();
        if (parent != null) {
            addWithAncestors(parent, output);
        }
    }

    private static Map<String, List<UnrProperty>> groupProperties(List<UnrProperty> properties) {
        Map<String, List<UnrProperty>> result = new LinkedHashMap<>();
        for (UnrProperty property : properties) {
            result.computeIfAbsent(key(property.name), ignored -> new ArrayList<>()).add(property);
        }
        return result;
    }

    private static List<Path> expand(List<Path> inputs) throws IOException {
        List<Path> result = new ArrayList<>();
        for (Path input : inputs) {
            if (Files.isDirectory(input)) {
                try (Stream<Path> stream = Files.list(input)) {
                    stream.filter(Files::isRegularFile)
                            .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".u"))
                            .sorted(Comparator.comparing(path -> path.getFileName().toString().toLowerCase(Locale.ROOT)))
                            .forEach(result::add);
                }
            } else {
                result.add(input);
            }
        }
        if (result.isEmpty()) {
            throw new IllegalArgumentException("no .u defaults packages supplied");
        }
        return result;
    }

    private static String key(String text) {
        return text.toLowerCase(Locale.ROOT);
    }

    private static String shortClassName(String text) {
        int dot = text.lastIndexOf('.');
        return dot < 0 ? text : text.substring(dot + 1);
    }

    private static String packageName(Path path) {
        String name = path.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(0, dot);
    }

    private static String hex(byte[] raw) {
        return hex(raw, 0, raw.length);
    }

    private static String hex(byte[] raw, int at, int count) {
        final char[] digits = "0123456789ABCDEF".toCharArray();
        char[] text = new char[count * 2];
        for (int i = 0; i < count; i++) {
            int value = raw[at + i] & 0xFF;
            text[i * 2] = digits[value >>> 4];
            text[i * 2 + 1] = digits[value & 0x0F];
        }
        return new String(text);
    }

    private static String md5(byte[] data) {
        try {
            return hex(MessageDigest.getInstance("MD5").digest(data));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, Object> propertyMap(UnrProperty property, PackageModel model) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("ordinal", property.ordinal);
        item.put("name", property.name);
        item.put("type", property.typeName());
        item.put("arrayIndex", property.arrayIndex < 0 ? null : property.arrayIndex);
        item.put("value", property.value);
        item.put("numericValue", property.numericValue);
        item.put("objectRef", property.objectRef);
        item.put("objectRefText", property.objectRef == null ? null
                : UnrPropertyReader.referenceText(model.map, property.objectRef));
        item.put("referenceScope", property.objectRef == null ? null : model.path.getFileName().toString());
        item.put("structName", property.structName);
        item.put("arrayKind", property.arrayKind);
        item.put("arrayCount", property.arrayCount < 0 ? null : property.arrayCount);
        item.put("startInClassBody", property.start);
        item.put("dataAtInClassBody", property.dataAt);
        item.put("endInClassBody", property.end);
        item.put("rawHex", hex(property.raw));
        return item;
    }

    /** Move offsets from a temporary suffix slice back to the complete class body. */
    private static void translate(UnrObjectProperties block, int base) {
        block.propertiesAt += base;
        block.noneAt += base;
        block.noneEnd += base;
        block.propEnd += base;
        block.tailAt = block.propEnd;
        block.tailSize = 0;
        if (block.errorAt >= 0) {
            block.errorAt += base;
        }
        for (UnrProperty property : block.properties) {
            property.start += base;
            property.infoAt += base;
            property.headerEnd += base;
            property.dataAt += base;
            property.end += base;
            for (int i = 0; i < property.arrayRefOffsets.size(); i++) {
                property.arrayRefOffsets.set(i, property.arrayRefOffsets.get(i) + base);
            }
            for (UnrObjectProperties nested : property.arrayElements) {
                translate(nested, base);
            }
        }
    }

    private static final class PackageModel {
        private final Path path;
        private final byte[] source;
        private final MapPackage map;
        private final Map<Integer, ClassNode> classesByRef = new LinkedHashMap<>();

        private PackageModel(Path path, byte[] source, MapPackage map) {
            this.path = path;
            this.source = source;
            this.map = map;
        }

        private Map<String, Object> report() {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("path", path.toAbsolutePath().toString());
            item.put("sourceBytes", source.length);
            item.put("sourceMd5", md5(source));
            item.put("version", map.header.version);
            item.put("licensee", map.header.licensee);
            item.put("names", map.names.size());
            item.put("imports", map.imports.size());
            item.put("exports", map.exports.size());
            item.put("classObjects", classesByRef.size());
            return item;
        }
    }

    private static final class MetadataProperty {
        private final String name;
        private final String type;
        private final ClassNode declaringClass;

        private MetadataProperty(String name, String type, ClassNode declaringClass) {
            this.name = name;
            this.type = type;
            this.declaringClass = declaringClass;
        }
    }

    private static final class TaggedDefaults {
        private final int offset;
        private final int candidateCount;
        private final byte[] rawPrefix;
        private final UnrObjectProperties block;
        private final Map<String, List<UnrProperty>> byName;

        private TaggedDefaults(int offset, int candidateCount, byte[] rawPrefix, UnrObjectProperties block) {
            this.offset = offset;
            this.candidateCount = candidateCount;
            this.rawPrefix = rawPrefix;
            this.block = block;
            this.byName = groupProperties(block.properties);
        }
    }

    private static final class ClassNode {
        private final UnrDefaultsRegistry owner;
        private final PackageModel model;
        private final MapExport row;
        private final String name;
        private final String key;
        private final Map<String, MetadataProperty> localMetadata = new LinkedHashMap<>();
        private Map<String, MetadataProperty> inheritedMetadata;
        private ClassNode parent;
        private boolean parentResolved;
        private boolean defaultsAttempted;
        private TaggedDefaults defaults;
        private String defaultsStatus;

        private ClassNode(UnrDefaultsRegistry owner, PackageModel model, MapExport row) {
            this.owner = owner;
            this.model = model;
            this.row = row;
            this.name = UnrDefaultsRegistry.packageName(model.path) + "." + model.map.nameText(row.objectName);
            this.key = key(name);
            for (MapExport candidate : model.map.exports) {
                if (candidate.outerRef == row.index + 1 && candidate.classFullName != null
                        && candidate.classFullName.startsWith("Core.")
                        && candidate.classFullName.endsWith("Property")) {
                    String propertyName = model.map.nameText(candidate.objectName);
                    String type = shortClassName(candidate.classFullName);
                    localMetadata.putIfAbsent(key(propertyName),
                            new MetadataProperty(propertyName, type, this));
                }
            }
        }

        private ClassNode parent() {
            if (parentResolved) {
                return parent;
            }
            parentResolved = true;
            int ref = row.superRef;
            if (ref > 0) {
                parent = model.classesByRef.get(ref);
            } else if (ref < 0 && -ref <= model.map.imports.size()) {
                MapImport imported = model.map.imports.get(-ref - 1);
                parent = owner.classes.get(key(imported.objectText));
            }
            return parent;
        }

        private Map<String, MetadataProperty> inheritedMetadata() {
            if (inheritedMetadata != null) {
                return inheritedMetadata;
            }
            Map<String, MetadataProperty> result = new LinkedHashMap<>();
            ClassNode current = this;
            Set<String> visited = new LinkedHashSet<>();
            for (int depth = 0; current != null && depth < 64 && visited.add(current.key); depth++) {
                for (Map.Entry<String, MetadataProperty> entry : current.localMetadata.entrySet()) {
                    result.putIfAbsent(entry.getKey(), entry.getValue());
                }
                current = current.parent();
            }
            inheritedMetadata = result;
            return result;
        }

        private DefaultAssignment findDefault(String propertyName) {
            ClassNode current = this;
            Set<String> visited = new LinkedHashSet<>();
            for (int depth = 0; current != null && depth < 64 && visited.add(current.key); depth++) {
                TaggedDefaults tagged = current.defaults();
                if (tagged != null) {
                    List<UnrProperty> values = tagged.byName.get(key(propertyName));
                    if (values != null && !values.isEmpty()) {
                        return new DefaultAssignment(current, tagged, values);
                    }
                }
                current = current.parent();
            }
            return null;
        }

        private TaggedDefaults defaults() {
            if (defaultsAttempted) {
                return defaults;
            }
            defaultsAttempted = true;
            Map<String, MetadataProperty> allowed = inheritedMetadata();
            if (allowed.isEmpty()) {
                defaultsStatus = "NO_PROPERTY_METADATA";
                return null;
            }
            if (row.body.length == 0) {
                defaultsStatus = "EMPTY_CLASS_BODY";
                return null;
            }
            List<Integer> candidates = new ArrayList<>();
            UnrObjectProperties first = null;
            for (int offset = 0; offset < row.body.length; offset++) {
                MapExport slice = new MapExport();
                slice.body = Arrays.copyOfRange(row.body, offset, row.body.length);
                UnrObjectProperties parsed = UnrPropertyReader.read(model.map, slice);
                if (!parsed.complete || parsed.tailSize != 0 || parsed.properties.isEmpty()
                        || !matches(parsed, allowed)) {
                    continue;
                }
                if (first == null) {
                    first = parsed;
                }
                candidates.add(offset);
            }
            if (candidates.isEmpty()) {
                defaultsStatus = "NO_METADATA_VALID_SUFFIX";
                return null;
            }
            int offset = candidates.get(0);
            translate(first, offset);
            defaults = new TaggedDefaults(offset, candidates.size(),
                    Arrays.copyOfRange(row.body, 0, offset), first);
            defaultsStatus = "FOUND_EARLIEST_METADATA_VALID_SUFFIX";
            return defaults;
        }

        private static boolean matches(UnrObjectProperties parsed,
                Map<String, MetadataProperty> allowed) {
            for (UnrProperty property : parsed.properties) {
                MetadataProperty expected = allowed.get(key(property.name));
                if (expected == null || !expected.type.equals(property.typeName())) {
                    return false;
                }
            }
            return true;
        }

        private Map<String, Object> report() {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("className", name);
            item.put("sourcePackage", model.path.getFileName().toString());
            item.put("sourceExportRef", row.index + 1);
            item.put("classBodyBytes", row.body.length);
            item.put("superRef", row.superRef);
            ClassNode superClass = parent();
            item.put("superClass", superClass == null ? null : superClass.name);
            List<Map<String, Object>> metadataRows = new ArrayList<>();
            for (MetadataProperty property : inheritedMetadata().values()) {
                Map<String, Object> metadata = new LinkedHashMap<>();
                metadata.put("name", property.name);
                metadata.put("type", property.type);
                metadata.put("declaringClass", property.declaringClass.name);
                metadataRows.add(metadata);
            }
            item.put("inheritedPropertyMetadata", metadataRows);
            TaggedDefaults tagged = defaults();
            item.put("detectionStatus", defaultsStatus);
            if (tagged == null) {
                item.put("taggedDefaults", null);
            } else {
                Map<String, Object> values = new LinkedHashMap<>();
                values.put("sourceOffset", tagged.offset);
                values.put("sourceAbsoluteOffset", row.serialOffset + tagged.offset);
                values.put("suffixCandidateCount", tagged.candidateCount);
                values.put("nativePrefixBytes", tagged.rawPrefix.length);
                values.put("nativePrefixHex", hex(tagged.rawPrefix));
                values.put("taggedBlockBytes", row.body.length - tagged.offset);
                values.put("propertiesAt", tagged.block.propertiesAt);
                values.put("noneAt", tagged.block.noneAt);
                values.put("noneEnd", tagged.block.noneEnd);
                List<Map<String, Object>> properties = new ArrayList<>();
                for (UnrProperty property : tagged.block.properties) {
                    properties.add(propertyMap(property, model));
                }
                values.put("properties", properties);
                item.put("taggedDefaults", values);
            }
            return item;
        }
    }

    public static final class DefaultAssignment {
        private final ClassNode sourceClass;
        private final TaggedDefaults defaults;
        private final List<UnrProperty> occurrences;

        private DefaultAssignment(ClassNode sourceClass, TaggedDefaults defaults, List<UnrProperty> occurrences) {
            this.sourceClass = sourceClass;
            this.defaults = defaults;
            this.occurrences = occurrences;
        }
    }

    public static final class PropertyResolution {
        public final String name;
        public final String metadataType;
        public final String declaringClass;
        public final String presence;
        public String status;
        public final List<Integer> serializedOrdinals = new ArrayList<>();
        public DefaultAssignment defaultAssignment;

        private PropertyResolution(String name, String metadataType, String declaringClass, String presence) {
            this.name = name;
            this.metadataType = metadataType;
            this.declaringClass = declaringClass;
            this.presence = presence;
        }
    }

    public static final class ObjectResolution {
        public final String className;
        public final boolean classFound;
        public final List<PropertyResolution> properties = new ArrayList<>();

        private ObjectResolution(String className, boolean classFound) {
            this.className = className;
            this.classFound = classFound;
        }
    }

    /** Typed access to tagged defaults, including the package needed to decode nested tags. */
    public static List<DefaultTag> defaultTags(PropertyResolution resolution) {
        List<DefaultTag> result = new ArrayList<>();
        if (resolution.defaultAssignment != null) {
            MapPackage source = resolution.defaultAssignment.sourceClass.model.map;
            for (UnrProperty property : resolution.defaultAssignment.occurrences) {
                result.add(new DefaultTag(source, property));
            }
        }
        return result;
    }

    public static final class DefaultTag {
        public final MapPackage sourcePackage;
        public final UnrProperty property;

        private DefaultTag(MapPackage sourcePackage, UnrProperty property) {
            this.sourcePackage = sourcePackage;
            this.property = property;
        }
    }

    /** JSON form of one per-object property resolution, retaining provenance. */
    public static Map<String, Object> resolutionMap(PropertyResolution resolution) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", resolution.name);
        item.put("metadataType", resolution.metadataType);
        item.put("declaringClass", resolution.declaringClass);
        item.put("presence", resolution.presence);
        item.put("source", resolution.status);
        item.put("serializedOrdinals", new ArrayList<>(resolution.serializedOrdinals));
        DefaultAssignment assignment = resolution.defaultAssignment;
        if (assignment == null) {
            item.put("value", null);
            item.put("numericValue", null);
            item.put("objectRef", null);
            item.put("unresolved", "UNRESOLVED_NATIVE_DEFAULT".equals(resolution.status));
            return item;
        }
        ClassNode source = assignment.sourceClass;
        item.put("sourcePackage", source.model.path.getFileName().toString());
        item.put("sourceClass", source.name);
        item.put("sourceExportRef", source.row.index + 1);
        item.put("sourceOffset", assignment.defaults.offset);
        List<Map<String, Object>> values = new ArrayList<>();
        for (UnrProperty property : assignment.occurrences) {
            values.add(propertyMap(property, source.model));
        }
        item.put("defaultOccurrences", values);
        if (assignment.occurrences.size() == 1) {
            UnrProperty property = assignment.occurrences.get(0);
            item.put("value", property.value);
            item.put("numericValue", property.numericValue);
            item.put("objectRef", property.objectRef);
            item.put("objectRefText", property.objectRef == null ? null
                    : UnrPropertyReader.referenceText(source.model.map, property.objectRef));
            item.put("referenceScope", property.objectRef == null ? null
                    : source.model.path.getFileName().toString());
        } else {
            item.put("value", null);
            item.put("numericValue", null);
            item.put("objectRef", null);
        }
        return item;
    }
}
