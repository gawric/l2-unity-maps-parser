package savemap.square;

/** One row of square.json. {@code vertices} is set only for the sun-mask part. */
public final class Manifest {
    public final String kind;
    public final String file;
    public final String vertices;

    public Manifest(String kind, String file) {
        this(kind, file, null);
    }

    public Manifest(String kind, String file, String vertices) {
        this.kind = kind;
        this.file = file;
        this.vertices = vertices;
    }
}
