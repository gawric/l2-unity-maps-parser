package savemap;

/**
 * One row of the export table plus the bytes Serialize reads for that object.
 * A reference to this row is the positive index (index + 1).
 * body is still the raw object. Known classes have a role() text.
 * Fields inside body are not split yet; until they are, they stay in body.
 */
public final class MapExport {
    public int index;
    /** Offset of this row inside the export table, not the offset of body. */
    public int tableOffset;
    /** Class reference. Positive export, negative import, 0 = classless. */
    public int classRef;
    /** Super class reference. Same sign rules as classRef. Often 0. */
    public int superRef;
    /**
     * Outer object. 0 = the package itself. A StaticMeshInstance usually points
     * at its StaticMeshActor.
     */
    public int outerRef;
    /** Name-table index. */
    public int objectName;
    /** Object flags (Public, HasStack, and the rest). */
    public int objectFlags;
    /** Byte length of body. */
    public int serialSize;
    /** Absolute file offset of body. */
    public int serialOffset;
    /** Resolved class name, for example Engine.TerrainSector. */
    public String classFullName;
    /** Resolved object name, without the package prefix. */
    public String objectText;
    /** Exact bytes of the export-table row. */
    public byte[] raw;
    /** Exact bytes at serialOffset, length serialSize. Empty when serialSize is 0. */
    public byte[] body;

    /** What this export is, in map terms. Unknown classes keep their Unreal name. */
    public String role() {
        String shortName = classFullName == null ? "" : classFullName;
        int dot = shortName.lastIndexOf('.');
        if (dot >= 0) {
            shortName = shortName.substring(dot + 1);
        }
        switch (shortName) {
            case "Level":
                return "Level: список актёров квадрата. Новый дом должен попасть сюда, иначе клиент его не поставит.";
            case "TerrainInfo":
                return "TerrainInfo: слои земли, масштаб, матрица ToWorld / ToMaskmap.";
            case "TerrainSector":
                return "TerrainSector: кусок 16x16. В хвосте 8 окон тени по 289 байт.";
            case "StaticMeshActor":
                return "StaticMeshActor: поставленный меш. Location и Rotation лежат в body.";
            case "StaticMeshInstance":
                return "StaticMeshInstance: дочерний объект актёра. В хвосте 8 битовых масок вершин.";
            case "Texture":
                return "Texture: текстура внутри карты, часто альфа слоя.";
            case "Shader":
            case "FinalBlend":
            case "TexModifier":
            case "TexPanner":
            case "TexOscillator":
            case "TexRotator":
            case "Combiner":
                return shortName + ": материал или модификатор текстуры.";
            case "StaticMesh":
                return "StaticMesh: меш, вложенный в эту карту. Обычно меши лежат в другом пакете и приходят импортом.";
            case "LevelInfo":
                return "LevelInfo: имя квадрата, настройки уровня.";
            case "WaterVolume":
                return "WaterVolume: объём воды. Игрок плавает, когда стоит внутри него.";
            case "Brush":
                return "Brush: кисть BSP. Геометрия кисти лежит в Model и Polys.";
            case "Model":
                return "Model: BSP-геометрия кисти.";
            case "Polys":
                return "Polys: полигоны BSP-кисти.";
            case "Light":
                return "Light: точечный источник света на карте.";
            case "NSun":
            case "NMoon":
            case "NMovableSunLight":
                return shortName + ": солнце или луна уровня.";
            case "AmbientSoundObject":
                return "AmbientSoundObject: точечный звук на карте.";
            case "MusicVolume":
                return "MusicVolume: зона музыки.";
            default:
                if (shortName.isEmpty()) {
                    return "Класс не задан.";
                }
                return shortName + ": объект этого класса ещё не разобран по полям, байты лежат в body.";
        }
    }
}
