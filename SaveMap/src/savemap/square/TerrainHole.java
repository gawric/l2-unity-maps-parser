package savemap.square;

/**
 * QuadVisibilityBitmap and the original heightmap.
 * A hidden quad is omitted. Vertex height is not lowered.
 * The bitmap layout is read in {@link savemap.TerrainQuads}.
 */
public final class TerrainHole implements Part {
    @Override
    public Manifest write(Job job) throws Exception {
        savemap.TerrainQuads.write(job.map, job.out.resolve("terrain-quads.json"), job.clientRoot);
        return new Manifest("terrain", "terrain-quads.json");
    }
}
