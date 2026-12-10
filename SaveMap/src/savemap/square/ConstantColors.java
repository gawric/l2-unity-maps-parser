package savemap.square;

import savemap.HouseInspect;
import savemap.MapExport;
import savemap.MapPackage;
import savemap.PackageCrypt;
import savemap.PackageReader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** Reads the original four bytes of requested Engine.ConstantColor objects. */
public final class ConstantColors {
    private ConstantColors() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            throw new IllegalArgumentException("usage: ConstantColors <package.utx> <object>...");
        }
        Path file = Path.of(args[0]);
        byte[] source = Files.readAllBytes(file);
        PackageCrypt crypt = PackageCrypt.open(source, file.getFileName().toString());
        MapPackage pkg = PackageReader.read(crypt.decode(source), file.getFileName().toString());
        StringBuilder json = new StringBuilder("{\"package\":")
                .append(quote(file.getFileName().toString().replaceFirst("\\.[^.]+$", "")))
                .append(",\"colors\":[");
        int written = 0;
        for (int i = 1; i < args.length; i++) {
            String requested = args[i];
            MapExport found = null;
            for (MapExport export : pkg.exports) {
                if (pkg.nameText(export.objectName).equalsIgnoreCase(requested)
                        && "ConstantColor".equals(HouseInspect.shortClass(export))) {
                    found = export;
                    break;
                }
            }
            if (found == null) {
                throw new IllegalArgumentException("No ConstantColor '" + requested + "' in " + file);
            }
            HouseInspect.Prop color = null;
            for (HouseInspect.Prop property : HouseInspect.parseObject(pkg, found).properties) {
                if ("Color".equals(property.name) && property.type == 10
                        && "Color".equals(property.structName) && property.size == 4) {
                    color = property;
                    break;
                }
            }
            if (color == null) {
                throw new IllegalArgumentException("No four-byte Color property in " + file + ": " + requested);
            }
            if (written++ > 0) {
                json.append(',');
            }
            json.append("{\"name\":").append(quote(pkg.nameText(found.objectName))).append(",\"rgba\":[");
            for (int channel = 0; channel < 4; channel++) {
                if (channel > 0) {
                    json.append(',');
                }
                json.append(found.body[color.dataAt + channel] & 0xFF);
            }
            json.append("]}");
        }
        json.append("]}");
        System.out.println(json);
    }

    private static String quote(String text) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\"' -> out.append("\\\"");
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
        return out.append('\"').toString();
    }
}
