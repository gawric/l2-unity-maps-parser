package savemap.unr;

import java.util.ArrayList;
import java.util.List;

/** Property block and not-yet-interpreted native tail of one export. */
public final class UnrObjectProperties {
    public final List<UnrProperty> properties = new ArrayList<>();
    public int propertiesAt;
    public int stackBytes;
    public int noneAt = -1;
    public int noneEnd = -1;
    public int propEnd;
    public int tailAt;
    public int tailSize;
    public boolean complete;
    public int errorAt = -1;
    public String error;
}
