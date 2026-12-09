package savemap.square;

/**
 * One piece of a square. The math stays in the class that was checked
 * against the client (BspSurface, BrushFloorMesh, TerrainQuads, TerrainLayers).
 * A part only calls that class and names the JSON file.
 *
 * A new piece of the square is a new class plus one line in {@link Catalog#parts()}.
 */
public interface Part {
    /**
     * Writes this piece under {@code job.out}.
     * Returns the row for square.json, or null when the piece was skipped.
     */
    Manifest write(Job job) throws Exception;
}
