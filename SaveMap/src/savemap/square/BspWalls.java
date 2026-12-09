package savemap.square;

/**
 * Visible walls from the render nodes of the level BSP. Every triangle keeps
 * its saved Beast lightmap reference and UV2, exactly like the floor export.
 */
public final class BspWalls implements Part {
    @Override
    public Manifest write(Job job) throws Exception {
        savemap.BspLightmap.export(job.map, job.out, job.box, job.clientRoot);
        return new Manifest("bspWalls", "bsp-walls.json");
    }
}
