package savemap.square;

import java.nio.file.Path;

/**
 * Horizontal faces of the rendered world BSP. Every triangle keeps its node's
 * saved Beast lightmap reference and UV2. The source FPoly list is not used:
 * it has no render-node iLightMap and still contains uncut brush faces.
 */
public final class Floors implements Part {
    @Override
    public Manifest write(Job job) throws Exception {
        savemap.BspLightmap.export(job.map, job.out, job.box, job.clientRoot);
        return new Manifest("floors", "floors.json");
    }
}
