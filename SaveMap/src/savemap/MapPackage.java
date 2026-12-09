package savemap;

import java.util.ArrayList;
import java.util.List;

/**
 * One .unr as a Java model.
 * SaveMap reads a Classic map into this and writes a new .unr from it.
 * Known container fields are named. Bytes that belong to no field are MapGap unrXX.
 * Object bodies stay raw until that class gets its own fields.
 */
public final class MapPackage {
    public String sourceName;
    public int fileSize;
    public MapHeader header = new MapHeader();
    public final List<MapName> names = new ArrayList<>();
    public final List<MapImport> imports = new ArrayList<>();
    public final List<MapExport> exports = new ArrayList<>();
    public final List<MapGap> gaps = new ArrayList<>();

    public String nameText(int index) {
        if (index < 0 || index >= names.size()) {
            return "?" + index;
        }
        return names.get(index).text;
    }
}
