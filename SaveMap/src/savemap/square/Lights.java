package savemap.square;

import savemap.PackageCrypt;
import savemap.PackageReader;
import savemap.MapPackage;
import savemap.unr.UnrJson;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Every original Engine.Light in the square; no additional Unity lighting is implied. */
public final class Lights implements Part {
    public static void main(String[] args) throws Exception {
        if (args.length != 8) {
            throw new IllegalArgumentException("usage: Lights <map.unr> <outDir> <minX minY minZ maxX maxY maxZ>");
        }
        Path map = Path.of(args[0]);
        Path out = Path.of(args[1]);
        float[] box = new float[6];
        for (int i = 0; i < 6; i++) {
            box[i] = Float.parseFloat(args[i + 2]);
        }
        Files.createDirectories(out);
        new Lights().write(Job.create(map, out, box, null, null, null));
    }

    @Override
    public Manifest write(Job job) throws Exception {
        byte[] source = Files.readAllBytes(job.map);
        PackageCrypt crypt = PackageCrypt.open(source, job.map.getFileName().toString());
        MapPackage map = PackageReader.read(crypt.decode(source), job.map.getFileName().toString());
        List<Map<String, Object>> rows = new ArrayList<>();
        int coronas = 0;
        for (SquareLight light : SquareLights.all(map)) {
            if (!inside(light.location, job.box)) {
                continue;
            }
            rows.add(light.map());
            if (light.corona) {
                coronas++;
            }
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("kind", "lights");
        root.put("format", 1);
        root.put("coordinateSpace", "Unreal; Unity position=(y,z,x)/52.5");
        root.put("unityLightEnabled", false);
        root.put("reason", "Baked BSP and StaticMesh light already includes these sources");
        root.put("lights", rows);
        UnrJson.write(job.out.resolve("lights.json"), root);
        System.out.printf(Locale.US, "lights=%d coronas=%d file=%s%n",
                rows.size(), coronas, job.out.resolve("lights.json"));
        return new Manifest("lights", "lights.json");
    }

    private static boolean inside(float[] location, float[] box) {
        if (box == null) {
            return true;
        }
        for (int i = 0; i < 3; i++) {
            if (location[i] < box[i] || location[i] > box[i + 3]) {
                return false;
            }
        }
        return true;
    }
}
