package savemap.square;

import savemap.HouseInspect;
import savemap.MapExport;
import savemap.MapImport;
import savemap.MapPackage;
import savemap.PackageCrypt;
import savemap.PackageReader;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Reads serialized Shader channels that UModel does not preserve in props.txt.
 * FadeColor, TexRotator and TexPanner are expanded recursively; external references
 * retain their real package and class instead of being flattened into a bitmap.
 */
public final class MaterialModifiers {
    private static final String[] SHADER_CHANNELS = {
            "Diffuse", "Opacity", "SelfIllumination", "SelfIlluminationMask",
            "Specular", "SpecularityMask"
    };

    private MaterialModifiers() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("usage: MaterialModifiers <package.utx>");
        }
        Path file = Path.of(args[0]);
        byte[] source = Files.readAllBytes(file);
        PackageCrypt crypt = PackageCrypt.open(source, file.getFileName().toString());
        String packageName = file.getFileName().toString().replaceFirst("\\.[^.]+$", "");
        MapPackage pkg = PackageReader.read(crypt.decode(source), file.getFileName().toString());
        List<Object> shaders = new ArrayList<>();
        for (MapExport row : pkg.exports) {
            if ("Shader".equals(HouseInspect.shortClass(row))) {
                shaders.add(describeExport(pkg, row, packageName, 0, new HashSet<>()));
            }
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("package", packageName);
        root.put("shaders", shaders);
        StringBuilder json = new StringBuilder();
        appendJson(json, root);
        System.out.println(json);
    }

    private static Map<String, Object> describeReference(
            MapPackage pkg, int ref, String packageName, int depth, Set<Integer> history) {
        if (ref == 0) {
            return null;
        }
        if (depth > 16) {
            throw new IllegalArgumentException("Material reference chain is deeper than 16 in " + packageName);
        }
        if (ref < 0) {
            int index = -ref - 1;
            if (index >= pkg.imports.size()) {
                throw new IllegalArgumentException("Invalid import reference " + ref + " in " + packageName);
            }
            MapImport row = pkg.imports.get(index);
            String qualified = row.objectText;
            int separator = qualified.lastIndexOf('.');
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("type", shortName(row.classFullName));
            result.put("package", separator > 0 ? qualified.substring(0, separator) : packageName);
            result.put("name", separator > 0 ? qualified.substring(separator + 1) : qualified);
            return result;
        }
        int index = ref - 1;
        if (index >= pkg.exports.size()) {
            throw new IllegalArgumentException("Invalid export reference " + ref + " in " + packageName);
        }
        return describeExport(pkg, pkg.exports.get(index), packageName, depth, history);
    }

    private static Map<String, Object> describeExport(
            MapPackage pkg, MapExport row, String packageName, int depth, Set<Integer> history) {
        int ref = row.index + 1;
        if (!history.add(ref)) {
            throw new IllegalArgumentException("Circular material reference at "
                    + packageName + "/" + pkg.nameText(row.objectName));
        }
        try {
            String type = HouseInspect.shortClass(row);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("type", type);
            result.put("package", packageName);
            result.put("name", pkg.nameText(row.objectName));
            HouseInspect.ParsedObject parsed = HouseInspect.parseObject(pkg, row);
            if ("Shader".equals(type)) {
                Map<String, Object> channels = new LinkedHashMap<>();
                for (String channel : SHADER_CHANNELS) {
                    HouseInspect.Prop property = find(parsed, channel);
                    if (property != null && property.objectRef != 0) {
                        channels.put(channel, describeReference(
                                pkg, property.objectRef, packageName, depth + 1, history));
                    }
                }
                result.put("channels", channels);
            } else if ("FadeColor".equals(type)) {
                result.put("color1", color(row, find(parsed, "Color1")));
                result.put("color2", color(row, find(parsed, "Color2")));
                result.put("fadePeriod", number(row, find(parsed, "FadePeriod"), 1.0f));
                result.put("fadePhase", number(row, find(parsed, "FadePhase"), 0.0f));
                result.put("colorFadeType", integer(row, find(parsed, "ColorFadeType"), 0));
            } else if ("TexPanner".equals(type)) {
                result.put("panRate", number(row, find(parsed, "PanRate"), 0.0f));
                HouseInspect.Prop direction = find(parsed, "PanDirection");
                result.put("pitch", rotationComponent(row, direction, 0));
                result.put("yaw", rotationComponent(row, direction, 4));
                result.put("roll", rotationComponent(row, direction, 8));
                HouseInspect.Prop material = find(parsed, "Material");
                if (material != null && material.objectRef != 0) {
                    result.put("material", describeReference(
                            pkg, material.objectRef, packageName, depth + 1, history));
                }
            } else if ("TexRotator".equals(type)) {
                result.put("rotationType", integer(row, find(parsed, "TexRotationType"), 0));
                HouseInspect.Prop rotation = find(parsed, "Rotation");
                result.put("pitch", rotationComponent(row, rotation, 0));
                result.put("yaw", rotationComponent(row, rotation, 4));
                result.put("roll", rotationComponent(row, rotation, 8));
                result.put("uOffset", number(row, find(parsed, "UOffset"), 0.0f));
                result.put("vOffset", number(row, find(parsed, "VOffset"), 0.0f));
                HouseInspect.Prop material = find(parsed, "Material");
                if (material != null && material.objectRef != 0) {
                    result.put("material", describeReference(
                            pkg, material.objectRef, packageName, depth + 1, history));
                }
            } else if (!"Texture".equals(type)) {
                HouseInspect.Prop material = find(parsed, "Material");
                if (material != null && material.objectRef != 0) {
                    result.put("material", describeReference(
                            pkg, material.objectRef, packageName, depth + 1, history));
                }
            }
            return result;
        } finally {
            history.remove(ref);
        }
    }

    private static HouseInspect.Prop find(HouseInspect.ParsedObject parsed, String name) {
        for (HouseInspect.Prop property : parsed.properties) {
            if (name.equals(property.name)) {
                return property;
            }
        }
        return null;
    }

    private static List<Integer> color(MapExport row, HouseInspect.Prop property) {
        List<Integer> result = new ArrayList<>(4);
        if (property == null || property.size != 4) {
            for (int i = 0; i < 4; i++) {
                result.add(0);
            }
            return result;
        }
        // UStructProperty serializes Core.Color through UStruct::SerializeBin.
        // Object.uc declares its fields as B, G, R, A, while Unity expects RGBA.
        int[] rgbaFromBgra = {2, 1, 0, 3};
        for (int channel : rgbaFromBgra) {
            result.add(row.body[property.dataAt + channel] & 0xFF);
        }
        return result;
    }

    private static float number(MapExport row, HouseInspect.Prop property, float fallback) {
        if (property == null || property.size == 0) {
            return fallback;
        }
        ByteBuffer bytes = ByteBuffer.wrap(row.body).order(ByteOrder.LITTLE_ENDIAN);
        if (property.type == 4 && property.size == 4) {
            return bytes.getFloat(property.dataAt);
        }
        if (property.size == 1) {
            return row.body[property.dataAt] & 0xFF;
        }
        if (property.size == 4) {
            return bytes.getInt(property.dataAt);
        }
        return fallback;
    }

    private static int integer(MapExport row, HouseInspect.Prop property, int fallback) {
        return Math.round(number(row, property, fallback));
    }

    private static int rotationComponent(MapExport row, HouseInspect.Prop property, int offset) {
        if (property == null || property.size != 12) {
            return 0;
        }
        return ByteBuffer.wrap(row.body).order(ByteOrder.LITTLE_ENDIAN)
                .getInt(property.dataAt + offset);
    }

    private static String shortName(String text) {
        int separator = text == null ? -1 : text.lastIndexOf('.');
        return separator >= 0 ? text.substring(separator + 1) : text;
    }

    @SuppressWarnings("unchecked")
    private static void appendJson(StringBuilder out, Object value) {
        if (value == null) {
            out.append("null");
        } else if (value instanceof String) {
            quote(out, (String) value);
        } else if (value instanceof Number) {
            if (value instanceof Float || value instanceof Double) {
                double number = ((Number) value).doubleValue();
                if (!Double.isFinite(number)) {
                    throw new IllegalArgumentException("Non-finite material number");
                }
            }
            out.append(value.toString());
        } else if (value instanceof Map) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> entry : ((Map<String, Object>) value).entrySet()) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                quote(out, entry.getKey());
                out.append(':');
                appendJson(out, entry.getValue());
            }
            out.append('}');
        } else if (value instanceof Iterable) {
            out.append('[');
            boolean first = true;
            for (Object item : (Iterable<Object>) value) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                appendJson(out, item);
            }
            out.append(']');
        } else {
            throw new IllegalArgumentException("Unsupported JSON value " + value.getClass());
        }
    }

    private static void quote(StringBuilder out, String text) {
        out.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }
}
