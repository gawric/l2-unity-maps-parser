package savemap;

/**
 * One row of the import table. The map does not contain this object.
 * The client loads it from another package (Engine, a mesh .usx, a texture .utx).
 * A reference to this row is the negative index -(index + 1).
 */
public final class MapImport {
    public int index;
    public int offset;
    /** Name-table index of the package that owns the class, for example Engine. */
    public int classPackage;
    /** Name-table index of the class, for example StaticMesh or Class. */
    public int className;
    /**
     * Outer object. 0 = this package. Positive = export (index + 1).
     * Negative = import -(index + 1). Stored on disk as a plain int, not a compact int.
     */
    public int outerRef;
    /** Name-table index of this import's object name. */
    public int objectName;
    /** Resolved "Package.Class", filled after the name table is read. */
    public String classFullName;
    /** Resolved object name. */
    public String objectText;
    public byte[] raw;
}
