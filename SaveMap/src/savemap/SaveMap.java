package savemap;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Reads a Classic map into the Java model and writes a new .unr from that model.
 *
 *   javac -encoding UTF-8 -d out src/savemap/*.java
 *   java -cp out savemap.SaveMap <in.unr> <out.unr>
 *
 * The written file is the one to try in the High Elf client. Do not overwrite
 * the client's map until this report says the bytes match.
 */
public final class SaveMap {
    private SaveMap() {
    }

    public static void main(String[] args) throws Exception {
        Path in = Path.of(args.length > 0 ? args[0] : "17_25_Classic.unr");
        Path out = Path.of(args.length > 1
                ? args[1]
                : "out\\17_25_Classic.unr");
        byte[] source = Files.readAllBytes(in);
        PackageCrypt crypt = PackageCrypt.open(source, in.getFileName().toString());
        byte[] decoded = crypt.decode(source);
        MapPackage map = PackageReader.read(decoded, in.getFileName().toString());
        byte[] writtenDecoded = PackageWriter.write(map);
        byte[] written = crypt.encode(writtenDecoded);
        boolean same = source.length == written.length;
        int firstDiff = -1;
        if (same) {
            for (int i = 0; i < source.length; i++) {
                if (source[i] != written[i]) {
                    same = false;
                    firstDiff = i;
                    break;
                }
            }
        }
        if (out.getParent() != null) {
            Files.createDirectories(out.getParent());
        }
        Files.write(out, written);
        String report = report(map, crypt, in, out, source, written, same, firstDiff);
        Path reportPath = out.resolveSibling(out.getFileName().toString() + ".report.txt");
        Files.writeString(reportPath, report);
        System.out.print(report);
        if (!same) {
            throw new IllegalStateException("rewritten package differs at " + firstDiff);
        }
    }

    private static String report(
            MapPackage map,
            PackageCrypt crypt,
            Path in,
            Path out,
            byte[] source,
            byte[] written,
            boolean same,
            int firstDiff) throws Exception {
        StringBuilder text = new StringBuilder();
        text.append("source=").append(in.toAbsolutePath()).append('\n');
        text.append("written=").append(out.toAbsolutePath()).append('\n');
        text.append("crypt=").append(crypt.header.isEmpty() ? "none" : crypt.header)
                .append(" xor=").append(String.format("%02X", crypt.xorKey & 0xFF)).append('\n');
        text.append("fileSize=").append(map.fileSize).append('\n');
        text.append("version=").append(map.header.version)
                .append(" licensee=").append(map.header.licensee)
                .append(" flags=").append(map.header.packageFlags).append('\n');
        text.append("names=").append(map.names.size())
                .append(" imports=").append(map.imports.size())
                .append(" exports=").append(map.exports.size())
                .append(" gaps=").append(map.gaps.size()).append('\n');
        text.append("headerEnd=").append(map.header.headerEnd)
                .append(" nameOffset=").append(map.header.nameOffset)
                .append(" importOffset=").append(map.header.importOffset)
                .append(" exportOffset=").append(map.header.exportOffset).append('\n');
        for (MapGap gap : map.gaps) {
            text.append("gap ").append(gap.name)
                    .append(" offset=").append(gap.offset)
                    .append(" bytes=").append(gap.raw.length).append('\n');
        }
        text.append("bytesMatch=").append(same);
        if (!same) {
            text.append(" firstDiff=").append(firstDiff);
        }
        text.append('\n');
        text.append("md5source=").append(md5(source)).append('\n');
        text.append("md5written=").append(md5(written)).append('\n');
        text.append('\n');
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (MapExport export : map.exports) {
            String key = export.classFullName == null || export.classFullName.isEmpty()
                    ? "(no class)"
                    : export.classFullName;
            counts.merge(key, 1, Integer::sum);
        }
        counts.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .forEach(entry -> {
                    MapExport sample = null;
                    for (MapExport export : map.exports) {
                        String key = export.classFullName == null ? "" : export.classFullName;
                        if (key.equals(entry.getKey()) || (key.isEmpty() && "(no class)".equals(entry.getKey()))) {
                            sample = export;
                            break;
                        }
                    }
                    text.append(entry.getValue()).append('\t').append(entry.getKey()).append('\n');
                    if (sample != null) {
                        text.append("  ").append(sample.role()).append('\n');
                    }
                });
        return text.toString();
    }

    private static String md5(byte[] data) throws Exception {
        byte[] digest = MessageDigest.getInstance("MD5").digest(data);
        StringBuilder hex = new StringBuilder();
        for (byte value : digest) {
            hex.append(String.format("%02x", value));
        }
        return hex.toString();
    }
}
