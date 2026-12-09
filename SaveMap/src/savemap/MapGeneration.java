package savemap;

/** One FGenerationInfo. Two ints, nothing unknown. */
public final class MapGeneration {
    /** How many exports existed when this generation was saved. */
    public int exportCount;
    /** How many names existed when this generation was saved. */
    public int nameCount;

    public MapGeneration(int exportCount, int nameCount) {
        this.exportCount = exportCount;
        this.nameCount = nameCount;
    }
}
