package savemap.square;

/**
 * TerrainLayer color, AlphaMap and UScale/VScale.
 * The numbers are read in {@link savemap.TerrainLayers}.
 * PNG files are not painted here. The JSON names the Unity texture path.
 */
public final class TerrainPaint implements Part {
    @Override
    public Manifest write(Job job) throws Exception {
        savemap.TerrainLayers.write(job.map, job.out.resolve("terrain-layers.json"), job.unityTextures, job.clientRoot);
        return new Manifest("terrainLayers", "terrain-layers.json");
    }
}
