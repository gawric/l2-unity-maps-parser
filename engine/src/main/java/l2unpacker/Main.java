package l2unpacker;

import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;

public final class Main {
    public static void main(String[] args) {
        try {
            Args parsed = Args.parse(args);
            String json = switch (parsed.command) {
                case "info" -> PackageCommands.info();
                case "inspect" -> PackageCommands.inspect(new File(parsed.require("in")));
                case "export" -> PackageCommands.export(
                        new File(parsed.require("in")),
                        new File(parsed.require("out")),
                        parsed.get("entry"),
                        parsed.get("system") == null ? null : new File(parsed.get("system"))
                );
                case "dump" -> PackageCommands.dump(
                        new File(parsed.require("in")),
                        parsed.require("entry"),
                        parsed.get("system") == null ? null : new File(parsed.get("system"))
                );
                case "decrypt" -> PackageCommands.decrypt(
                        new File(parsed.require("in")),
                        new File(parsed.require("out"))
                );
                case "export-effects" -> PackageCommands.exportEffects(
                        new File(parsed.require("in")),
                        new File(parsed.require("out")),
                        parsed.get("entry"),
                        parsed.get("system") == null ? null : new File(parsed.get("system"))
                );
                case "map-emitters" -> PackageCommands.mapEmitters(
                        new File(parsed.require("in")),
                        parsed.get("system") == null ? null : new File(parsed.get("system")),
                        parsed.get("x") == null ? null : Double.valueOf(parsed.get("x")),
                        parsed.get("y") == null ? null : Double.valueOf(parsed.get("y")),
                        parsed.get("z") == null ? null : Double.valueOf(parsed.get("z")),
                        parsed.get("radius") == null ? null : Double.valueOf(parsed.get("radius"))
                );
                case "staticmesh-masks" -> PackageCommands.staticMeshMasks(
                        new File(parsed.require("in")),
                        parsed.require("entry"),
                        new File(parsed.require("out")),
                        parsed.get("system") == null ? null : new File(parsed.get("system"))
                );
                case "map-staticmesh-masks" -> PackageCommands.mapStaticMeshMasks(
                        new File(parsed.require("in")),
                        new File(parsed.require("out")),
                        parsed.get("system") == null ? null : new File(parsed.get("system"))
                );
                case "map-staticmesh-vertices" -> PackageCommands.mapStaticMeshVertices(
                        new File(parsed.require("in")),
                        new File(parsed.require("out")),
                        parsed.get("system") == null ? null : new File(parsed.get("system"))
                );
                case "shadow-threshold" -> PackageCommands.shadowThreshold(
                        new File(parsed.require("in")),
                        new File(parsed.require("system")),
                        new File(parsed.require("normals")),
                        new File(parsed.require("grid")),
                        new File(parsed.require("out"))
                );
                case "shadow-misses" -> PackageCommands.shadowMisses(
                        new File(parsed.require("in")),
                        new File(parsed.require("system")),
                        new File(parsed.require("normals")),
                        new File(parsed.require("cases"))
                );
                case "shadow-cases" -> PackageCommands.shadowCases(
                        new File(parsed.require("in")),
                        new File(parsed.require("system")),
                        new File(parsed.require("normals")),
                        new File(parsed.require("cases"))
                );
                case "shadow-rays" -> PackageCommands.shadowRays(
                        new File(parsed.require("in")),
                        new File(parsed.require("system")),
                        new File(parsed.require("normals")),
                        parsed.require("points")
                );
                // EMERGENCY ONLY. Terrain sun grid is ExtractStoredIntensity
                // (Output/ExtractStoredIntensity.java), not this ray rebake.
                case "terrain-normals" -> PackageCommands.terrainNormals(
                        new File(parsed.require("in")),
                        new File(parsed.require("out")),
                        new File(parsed.require("system")),
                        parsed.get("grid") == null ? null : new File(parsed.get("grid"))
                );
                // EMERGENCY ONLY. Shadow lands about half a meter off the tree.
                // Stored mask is ExtractStoredIntensity, not terrain-fan.
                case "terrain-fan" -> PackageCommands.terrainFan(
                        new File(parsed.require("in")),
                        new File(parsed.require("grid")),
                        new File(parsed.require("system")),
                        parsed.get("stored") == null ? null : new File(parsed.get("stored"))
                );
                default -> throw new IllegalArgumentException("unknown command: " + parsed.command);
            };
            System.out.print(json);
            System.out.flush();
        } catch (Exception e) {
            StringWriter sw = new StringWriter();
            e.printStackTrace(new PrintWriter(sw));
            System.out.print(Json.object(
                    "ok", false,
                    "error", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(),
                    "type", e.getClass().getName(),
                    "stack", sw.toString()
            ));
            System.out.flush();
            System.exit(1);
        }
    }
}
