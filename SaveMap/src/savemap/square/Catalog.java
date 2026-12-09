package savemap.square;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * The pieces of one square, in the order they are written.
 * Adding a piece is a new {@link Part} and one line in {@link #parts()}.
 */
public final class Catalog {
    private Catalog() {
    }

    public static List<Part> parts() {
        List<Part> parts = new ArrayList<>();
        parts.add(new BspWalls());
        parts.add(new Floors());
        parts.add(new ZoneEnvironments());
        parts.add(new StaticMeshes());
        parts.add(new SunMasks());
        parts.add(new TerrainHole());
        parts.add(new TerrainPaint());
        parts.add(new TerrainShadows());
        parts.add(new Lights());
        parts.add(new Effects());
        return parts;
    }

    public static void run(Job job) throws Exception {
        run(job, true);
    }

    public static void run(Job job, boolean includeEffects) throws Exception {
        Files.createDirectories(job.out);
        List<Manifest> rows = new ArrayList<>();
        for (Part part : parts()) {
            if (!includeEffects && part instanceof Effects) {
                System.out.println("effects skipped by --skip-effects");
                continue;
            }
            Manifest row = part.write(job);
            if (row != null) {
                rows.add(row);
            }
        }
        Files.writeString(job.out.resolve("square.json"), manifest(job, rows));
        System.out.println("square=" + job.id() + " file=" + job.out.resolve("square.json"));
    }

    private static String manifest(Job job, List<Manifest> rows) {
        StringBuilder out = new StringBuilder();
        out.append("{\n");
        out.append("  \"format\": 1,\n");
        out.append("  \"id\": \"").append(JsonText.quote(job.id())).append("\",\n");
        out.append("  \"uuPerMeter\": 52.5,\n");
        out.append("  \"parts\": [\n");
        for (int i = 0; i < rows.size(); i++) {
            Manifest row = rows.get(i);
            out.append("    {\"kind\": \"").append(JsonText.quote(row.kind)).append("\", ");
            out.append("\"file\": \"").append(JsonText.quote(row.file)).append("\"");
            if (row.vertices != null) {
                out.append(", \"vertices\": \"").append(JsonText.quote(row.vertices)).append("\"");
            }
            out.append("}");
            if (i + 1 < rows.size()) {
                out.append(",");
            }
            out.append("\n");
        }
        out.append("  ]\n}\n");
        return out.toString();
    }
}
