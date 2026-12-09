package savemap.square;

import java.nio.file.Path;

/**
 * Exports one High Elf map square into the JSON folder Unity builds from.
 *
 *   java -cp SaveMap/out savemap.square.Square map.unr outDir all
 *       [--textures Assets/Resources/Data/Textures] [--system client/system] [--engine L2Engine.jar]
 *       [--skip-effects]
 *
 *   java -cp SaveMap/out savemap.square.Square map.unr outDir minX minY minZ maxX maxY maxZ
 *       [--textures Assets/Resources/Data/Textures] [--system client/system] [--engine L2Engine.jar]
 *       [--skip-effects]
 *
 * The six numbers are Unreal units. They cut BSP walls, horizontal world-BSP
 * floors with their saved lightmaps, and static meshes. "all" disables that
 * filter and exports the complete map. The map file has to sit in the client
 * Maps folder. A new piece of the square is a class in this package and one
 * line in Catalog.parts. See README.md.
 */
public final class Square {
    private Square() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            throw new IllegalArgumentException(
                    "usage: Square <map.unr> <outDir> <all | minX minY minZ maxX maxY maxZ>"
                            + " [--textures dir] [--system dir] [--engine jar] [--skip-effects]");
        }
        Path map = Path.of(args[0]);
        Path out = Path.of(args[1]);
        boolean all = "all".equalsIgnoreCase(args[2]);
        float[] box = null;
        int optionsAt = 3;
        if (!all) {
            if (args.length < 8) {
                throw new IllegalArgumentException("six box coordinates are required, or 'all'");
            }
            box = new float[6];
            for (int i = 0; i < 6; i++) {
                box[i] = Float.parseFloat(args[i + 2]);
            }
            optionsAt = 8;
        }
        Path textures = null;
        Path system = null;
        Path engine = null;
        boolean includeEffects = true;
        for (int i = optionsAt; i < args.length; i++) {
            String flag = args[i];
            if ("--skip-effects".equals(flag)) {
                includeEffects = false;
                continue;
            }
            if (i + 1 >= args.length) {
                throw new IllegalArgumentException("missing value for " + flag);
            }
            String value = args[++i];
            switch (flag) {
                case "--textures" -> textures = Path.of(value);
                case "--system" -> system = Path.of(value);
                case "--engine" -> engine = Path.of(value);
                default -> throw new IllegalArgumentException("unknown option " + flag);
            }
        }
        Catalog.run(Job.create(map, out, box, textures, system, engine), includeEffects);
    }
}
