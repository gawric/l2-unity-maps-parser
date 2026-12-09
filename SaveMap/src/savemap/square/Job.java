package savemap.square;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * One export. The map file has to sit in the client Maps folder:
 * wall UVs read texture sizes from the sibling Textures folder.
 */
public final class Job {
    public final Path map;
    public final Path out;
    /** Unreal units: minX minY minZ maxX maxY maxZ. Null exports the complete map. */
    public final float[] box;
    /** Client root, the parent of Maps. Null when the map is not inside Maps. */
    public final Path clientRoot;
    /**
     * Unity folder Assets/Resources/Data/Textures, when it can be seen from the
     * output directory or was passed as --textures. Null means the JSON still
     * names Assets/Resources/Data/Textures/&lt;package&gt;/&lt;name&gt;.png.
     */
    public final Path unityTextures;
    /** Client system directory. Sun masks need it. */
    public final Path systemDir;
    /** engine/build/libs/L2Engine.jar. Sun masks need it. */
    public final Path engineJar;

    private Job(Path map, Path out, float[] box, Path clientRoot, Path unityTextures,
            Path systemDir, Path engineJar) {
        this.map = map;
        this.out = out;
        this.box = box;
        this.clientRoot = clientRoot;
        this.unityTextures = unityTextures;
        this.systemDir = systemDir;
        this.engineJar = engineJar;
    }

    public static Job create(Path map, Path out, float[] box, Path textures, Path system, Path engine)
            throws Exception {
        Path maps = map.getParent();
        Path client = maps == null ? null : maps.getParent();
        // A copied UNR may live in an analysis folder. In that case the explicit
        // --system option, not the copied map's parent, identifies the client root.
        if (system != null) {
            Path systemRoot = system.toAbsolutePath().normalize();
            if (Files.isDirectory(systemRoot)) {
                system = systemRoot;
                client = systemRoot.getParent();
            }
        }
        if (textures == null) {
            Path data = out.getParent() == null ? null : out.getParent().getParent();
            Path guess = data == null ? null : data.resolve("Textures");
            if (guess != null && Files.isDirectory(guess)) {
                textures = guess;
            }
        }
        if (system == null && client != null) {
            Path guess = client.resolve("system");
            if (Files.isDirectory(guess)) {
                system = guess;
            }
        }
        if (engine == null) {
            engine = findEngine();
        }
        return new Job(map, out, box, client, textures, system, engine);
    }

    public String id() {
        String name = map.getFileName().toString();
        if (name.endsWith(".unr")) {
            name = name.substring(0, name.length() - 4);
        }
        if (name.endsWith("_Classic")) {
            name = name.substring(0, name.length() - "_Classic".length());
        }
        return name;
    }

    private static Path findEngine() {
        Path[] candidates = {
                Path.of("engine", "build", "libs", "L2Engine.jar"),
                Path.of("..", "engine", "build", "libs", "L2Engine.jar")
        };
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return candidate.toAbsolutePath();
            }
        }
        return null;
    }
}
