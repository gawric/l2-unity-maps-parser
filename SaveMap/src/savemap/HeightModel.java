package savemap;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Высота земли — текстура Height.17_25 и перевод клетки в мир.
 *
 * Клиент читает отсчёт в ATerrainInfo::GetHeightmap: для формата G16
 * это беззнаковое короткое по адресу (y * ширина + x) * 2.
 * ATerrainInfo::HeightmapToWorld вычитает из (клеткаX, клеткаY, отсчёт)
 * центр рамки toWorld и умножает разность на её три оси.
 * Обратный перевод — WorldToHeightmap и рамка toMap.
 * Рамки лежат в хвосте TerrainInfo, их читает TerrainModel.
 *
 * После свойств None текстура пишет не пиксели. Сначала FShaderProperty
 * (версия пакета от 130): два байта, пять слотов, блок в 20 байт, массив стадий.
 * Стадия — имя и массив строк. Затем строка шейдера материала и два int16.
 * Уровни FMipmap идут следом: компактное число, у каждого int32 конца пикселей
 * в файле, компактная длина, байты, ширина, высота, два байта степени двойки.
 * Длину пикселей не меняют, тогда конец массива остаётся верным.
 *
 * Рамка сектора — шесть float: угол минимума и угол максимума.
 * X и Y берутся из HeightmapToWorld углов сетки и от высоты не зависят.
 * Z — минимум и максимум HeightmapToWorld по вершинам куска, от off
 * до off + size включительно. На исходной карте так уже записаны 111 секторов.
 * У остальных сохранённый Z теснее текущей текстуры: это Z одной из вершин
 * куска, но не крайних. После правки отсчётов в рамку пишутся настоящие крайние Z.
 * Location здания высота не двигает.
 *
 * Исходная текстура: SaveMap\built\original\T_17_25_Classic.utx.
 *
 *   javac -encoding UTF-8 -cp out -d out src/savemap/HeightModel.java
 *   java -cp out savemap.HeightModel
 */
public final class HeightModel {
    public static final float UU_PER_METER = 52.5f;

    private HeightModel() {
    }

    /** Три числа точки или оси. */
    public static final class Vec {
        public float x;
        public float y;
        public float z;

        Vec(float x, float y, float z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    /**
     * Рамка клиента. Преобразование точки V:
     * (V - origin) по осям X, Y, Z.
     */
    public static final class Coords {
        public Vec origin;
        public Vec xAxis;
        public Vec yAxis;
        public Vec zAxis;

        public Vec apply(float x, float y, float z) {
            float dx = x - origin.x;
            float dy = y - origin.y;
            float dz = z - origin.z;
            return new Vec(
                    dx * xAxis.x + dy * yAxis.x + dz * zAxis.x,
                    dx * xAxis.y + dy * yAxis.y + dz * zAxis.y,
                    dx * xAxis.z + dy * yAxis.z + dz * zAxis.z);
        }
    }

    /** Один уровень FMipmap. Пиксели G16 лежат в теле текстуры с dataAt. */
    public static final class Mip {
        public int endFile;
        public int dataAt;
        public int width;
        public int height;
        public int uBits;
        public int vBits;
    }

    /**
     * Один слот FShaderProperty. Современный формат: шесть байт и два int32.
     * Формат до версии 130: два байта и три int32.
     * Байты современного формата в памяти лежат по смещениям +2, +7, +0xC, +0x11, +0x16, +0x1B.
     * Его числа лежат по +0x20 и +0x34.
     */
    public static final class ShaderSlot {
        public final int[] bytes = new int[6];
        public int valueA;
        public int valueB;
        public int valueC;
    }

    /** Стадия материала: имя и строки по смещению +0x10. */
    public static final class Stage {
        public String name;
        public final List<String> lines = new ArrayList<>();
    }

    /**
     * Хвост UMaterial после свойств. Его пишет FShaderProperty::Serialize,
     * затем строка по +0x44 и два int16 по +0x50 и +0x52.
     */
    public static final class Shader {
        public int flag0;
        public int flag1;
        public final ShaderSlot[] slots = new ShaderSlot[5];
        /** Восемь байт блока +0x48 в порядке памяти 0..7. */
        public final int[] block = new int[8];
        public int blockA;
        public int blockB;
        public int blockC;
        public final List<Stage> stages = new ArrayList<>();
        public String code;
        public int material50;
        public int material52;
    }

    /** Отсчёты высоты и обе рамки перевода. */
    public static final class Field {
        public MapExport texture;
        public Shader shader;
        public Mip mip;
        /** Индекс y * width + x, значение 0..65535. */
        public int[] samples;
        /** HeightmapToWorld. */
        public Coords toWorld;
        /** WorldToHeightmap. */
        public Coords toMap;
        public float originX;
        public float originY;
        public float originZ;
        public float scaleZ;
        public float cell;
    }

    public static Field read(MapPackage textures, TerrainModel.Info info) {
        return readNamed(textures, info, "17_25");
    }

    /** Same as {@link #read}, but the G16 texture name is the map id (20_18, 17_25, ...). */
    public static Field readNamed(MapPackage textures, TerrainModel.Info info, String textureName) {
        MapExport texture = null;
        for (MapExport export : textures.exports) {
            if (!"Texture".equals(HouseInspect.shortClass(export))) {
                continue;
            }
            String name = textures.nameText(export.objectName);
            if (textureName.equals(name) || name.endsWith("." + textureName)) {
                texture = export;
                break;
            }
        }
        if (texture == null) {
            throw new IllegalStateException("Height." + textureName + " is missing");
        }
        HouseInspect.ParsedObject props = HouseInspect.parseObject(textures, texture);
        Bytes in = new Bytes(texture.body);
        in.pos = props.propEnd;
        Shader shader = readShader(in, textures.header.version, textures.header.licensee);
        int mipCount = in.compact();
        if (mipCount != 1) {
            throw new IllegalStateException("height mip count " + mipCount + " at " + in.pos);
        }
        Mip mip = new Mip();
        mip.endFile = in.i32();
        int length = in.compact();
        mip.dataAt = in.pos;
        if (length < 0 || in.pos + length > texture.body.length) {
            throw new IllegalStateException("mip length " + length);
        }
        in.pos += length;
        int afterPixels = texture.serialOffset + in.pos;
        if (mip.endFile != afterPixels) {
            throw new IllegalStateException("mip end " + mip.endFile + " file pos " + afterPixels);
        }
        mip.width = in.i32();
        mip.height = in.i32();
        mip.uBits = in.u8();
        mip.vBits = in.u8();
        if (in.remaining() != 0) {
            throw new IllegalStateException("texture tail " + in.remaining());
        }
        if (mip.width != mip.height || length != mip.width * mip.height * 2) {
            throw new IllegalStateException("height image " + mip.width + "x" + mip.height + " bytes " + length);
        }
        Field field = new Field();
        field.texture = texture;
        field.shader = shader;
        field.mip = mip;
        field.samples = new int[mip.width * mip.height];
        for (int i = 0; i < field.samples.length; i++) {
            int at = mip.dataAt + i * 2;
            field.samples[i] = (texture.body[at] & 0xFF) | ((texture.body[at + 1] & 0xFF) << 8);
        }
        if (info != null) {
            field.toWorld = coords(info.frameCell);
            field.toMap = coords(info.frameMap);
            Vec corner = field.toWorld.apply(0f, 0f, 0f);
            field.originX = corner.x;
            field.originY = corner.y;
            field.originZ = corner.z;
            field.scaleZ = field.toWorld.zAxis.z;
            field.cell = field.toWorld.xAxis.x;
        }
        return field;
    }

    /** Отсчёт G16. За краем карты клиент берёт последнюю клетку. */
    public static int sample(Field field, int x, int y) {
        if (x >= field.mip.width) {
            x = field.mip.width - 1;
        }
        if (y >= field.mip.height) {
            y = field.mip.height - 1;
        }
        if (x < 0) {
            x = 0;
        }
        if (y < 0) {
            y = 0;
        }
        return field.samples[y * field.mip.width + x];
    }

    /** Мировая точка вершины. В Z передаётся сам отсчёт, как его вернул GetHeightmap. */
    public static Vec heightmapToWorld(Field field, float cellX, float cellY, int sample) {
        return field.toWorld.apply(cellX, cellY, sample);
    }

    public static Vec worldToHeightmap(Field field, float x, float y, float z) {
        return field.toMap.apply(x, y, z);
    }

    /** Отсчёт, чья мировая Z равна заданной. */
    public static int sampleForWorldZ(Field field, float worldZ) {
        float raw = worldToHeightmap(field, field.originX, field.originY, worldZ).z;
        int sample = Math.round(raw);
        if (sample < 0) {
            return 0;
        }
        if (sample > 65535) {
            return 65535;
        }
        return sample;
    }

    public static void putSample(Field field, int x, int y, int sample) {
        if (x < 0 || y < 0 || x >= field.mip.width || y >= field.mip.height) {
            throw new IllegalStateException("cell " + x + "," + y);
        }
        if (sample < 0) {
            sample = 0;
        }
        if (sample > 65535) {
            sample = 65535;
        }
        int index = y * field.mip.width + x;
        field.samples[index] = sample;
        int at = field.mip.dataAt + index * 2;
        field.texture.body[at] = (byte) sample;
        field.texture.body[at + 1] = (byte) (sample >> 8);
    }

    /**
     * Горб. В центре прибавка даёт подъём riseUu, на радиусе она нулевая.
     * Возвращает число изменённых клеток.
     */
    public static int raise(Field field, int centerX, int centerY, int radius, float riseUu) {
        int delta = Math.round(riseUu / field.scaleZ);
        int changed = 0;
        for (int y = centerY - radius; y <= centerY + radius; y++) {
            for (int x = centerX - radius; x <= centerX + radius; x++) {
                if (x < 0 || y < 0 || x >= field.mip.width || y >= field.mip.height) {
                    continue;
                }
                double dist = Math.hypot(x - centerX, y - centerY);
                if (dist > radius) {
                    continue;
                }
                double add = delta * 0.5 * (1.0 + Math.cos(Math.PI * dist / radius));
                int raised = sample(field, x, y) + (int) Math.round(add);
                int before = sample(field, x, y);
                putSample(field, x, y, raised);
                if (sample(field, x, y) != before) {
                    changed++;
                }
            }
        }
        return changed;
    }

    /** Углы рамки сектора по текущим отсчётам. */
    public static float[] sectorBox(Field field, TerrainModel.Sector sector) {
        Vec min = heightmapToWorld(field, sector.offX, sector.offY, 0);
        Vec max = heightmapToWorld(field, sector.offX + sector.sizeX, sector.offY + sector.sizeY, 0);
        float minZ = Float.POSITIVE_INFINITY;
        float maxZ = Float.NEGATIVE_INFINITY;
        for (int y = sector.offY; y <= sector.offY + sector.sizeY; y++) {
            for (int x = sector.offX; x <= sector.offX + sector.sizeX; x++) {
                float z = heightmapToWorld(field, x, y, sample(field, x, y)).z;
                minZ = Math.min(minZ, z);
                maxZ = Math.max(maxZ, z);
            }
        }
        return new float[]{min.x, min.y, minZ, max.x, max.y, maxZ};
    }

    /** Записывает пересчитанные Z рамки. X и Y не трогает: они от сетки, не от высоты. */
    public static void writeSectorZ(MapPackage map, MapExport export, TerrainModel.Sector sector, Field field) {
        float[] box = sectorBox(field, sector);
        if (Math.abs(box[0] - sector.bound0) > 0.05f || Math.abs(box[1] - sector.bound1) > 0.05f
                || Math.abs(box[3] - sector.bound3) > 0.05f || Math.abs(box[4] - sector.bound4) > 0.05f) {
            throw new IllegalStateException(sector.name + " grid corners do not match the stored box");
        }
        int at = boxAt(map, export);
        putFloat(export.body, at + 8, box[2]);
        putFloat(export.body, at + 20, box[5]);
        sector.bound2 = box[2];
        sector.bound5 = box[5];
    }

    public static int boxAt(MapPackage map, MapExport sector) {
        HouseInspect.ParsedObject props = HouseInspect.parseObject(map, sector);
        Bytes in = new Bytes(sector.body);
        in.pos = props.propEnd;
        in.compact();
        in.i32();
        in.i32();
        in.i32();
        in.i32();
        return in.pos;
    }

    public static void putFloat(byte[] body, int at, float value) {
        int bits = Float.floatToIntBits(value);
        body[at] = (byte) bits;
        body[at + 1] = (byte) (bits >> 8);
        body[at + 2] = (byte) (bits >> 16);
        body[at + 3] = (byte) (bits >> 24);
    }

    public static String describe(Field field) {
        int min = 65535;
        int max = 0;
        for (int sample : field.samples) {
            min = Math.min(min, sample);
            max = Math.max(max, sample);
        }
        Vec peak = heightmapToWorld(field, 56f, 200f, sample(field, 56, 200));
        return String.format(Locale.US,
                "texture=Height.17_25 mip=%dx%d dataAt=%d endFile=%d%n"
                        + "shader=%s code=%d material=%d,%d%n"
                        + "sample=%d..%d%n"
                        + "toWorld origin=(%.6g %.6g %.6g) cell=%.6g heightScale=%.6g%n"
                        + "corner0=(%.6g %.6g %.6g)%n"
                        + "cell 56,200 sample=%d world=(%.1f %.1f %.1f)%n",
                field.mip.width, field.mip.height, field.mip.dataAt, field.mip.endFile,
                field.shader.stages.isEmpty() ? "" : field.shader.stages.get(0).name,
                field.shader.code.length(), field.shader.material50, field.shader.material52,
                min, max,
                field.toWorld.origin.x, field.toWorld.origin.y, field.toWorld.origin.z,
                field.cell, field.scaleZ,
                field.originX, field.originY, field.originZ,
                sample(field, 56, 200), peak.x, peak.y, peak.z);
    }

    public static void main(String[] args) throws Exception {
        Path textureIn = Path.of(args.length > 0 ? args[0] : "T_17_25_Classic.utx");
        Path mapIn = Path.of(args.length > 1 ? args[1] : "17_25_Classic.unr");
        Path reportPath = Path.of("out", "height-model.txt");
        byte[] textureSource = Files.readAllBytes(textureIn);
        PackageCrypt textureCrypt = PackageCrypt.open(textureSource, textureIn.getFileName().toString());
        MapPackage textures = PackageReader.read(textureCrypt.decode(textureSource), textureIn.getFileName().toString());
        byte[] mapSource = Files.readAllBytes(mapIn);
        PackageCrypt mapCrypt = PackageCrypt.open(mapSource, mapIn.getFileName().toString());
        MapPackage map = PackageReader.read(mapCrypt.decode(mapSource), mapIn.getFileName().toString());
        TerrainModel.Info info = null;
        for (MapExport export : map.exports) {
            if ("TerrainInfo".equals(HouseInspect.shortClass(export))) {
                info = TerrainModel.readInfo(map, export);
                break;
            }
        }
        if (info == null) {
            throw new IllegalStateException("no TerrainInfo");
        }
        Field field = read(textures, info);
        float worstZ = 0f;
        float worstXY = 0f;
        int sectors = 0;
        int exactZ = 0;
        int maxOnly = 0;
        int minOnly = 0;
        int bothOff = 0;
        StringBuilder worst = new StringBuilder();
        StringBuilder focus = new StringBuilder();
        for (MapExport export : map.exports) {
            if (!"TerrainSector".equals(HouseInspect.shortClass(export))) {
                continue;
            }
            TerrainModel.Sector sector = TerrainModel.readSector(map, export);
            float[] box = sectorBox(field, sector);
            float xy = Math.max(Math.abs(box[0] - sector.bound0), Math.max(Math.abs(box[1] - sector.bound1),
                    Math.max(Math.abs(box[3] - sector.bound3), Math.abs(box[4] - sector.bound4))));
            float dMin = box[2] - sector.bound2;
            float dMax = box[5] - sector.bound5;
            float z = Math.max(Math.abs(dMin), Math.abs(dMax));
            if (z <= 0.05f) {
                exactZ++;
            } else if (Math.abs(dMin) <= 0.05f) {
                maxOnly++;
            } else if (Math.abs(dMax) <= 0.05f) {
                minOnly++;
            } else {
                bothOff++;
            }
            if (z > worstZ) {
                worstZ = z;
                worst.setLength(0);
                worst.append(String.format(Locale.US,
                        "%s storedZ %.3f..%.3f calcZ %.3f..%.3f%n",
                        sector.name, sector.bound2, sector.bound5, box[2], box[5]));
            }
            if (sector.offX == 48 && sector.offY == 192) {
                focus.append(String.format(Locale.US,
                        "%s off=48,192 storedZ %.3f..%.3f calcZ %.3f..%.3f%n",
                        sector.name, sector.bound2, sector.bound5, box[2], box[5]));
            }
            worstXY = Math.max(worstXY, xy);
            sectors++;
        }
        String report = "source=" + textureIn.toAbsolutePath() + System.lineSeparator()
                + describe(field)
                + "sectors=" + sectors
                + String.format(Locale.US,
                        " worstXY=%.4f exactZ=%d maxOnly=%d minOnly=%d bothOff=%d worstZ=%.4f%n",
                        worstXY, exactZ, maxOnly, minOnly, bothOff, worstZ)
                + focus
                + worst;
        Files.writeString(reportPath, report);
        System.out.print(report);
        if (worstXY > 0.05f || exactZ == 0) {
            throw new IllegalStateException("HeightmapToWorld does not reproduce the sector grid");
        }
    }

    /**
     * FShaderProperty и хвост UMaterial. Современная ветка — версия пакета от 130
     * и licensee от 37. В подтверждённом T_19_21 (128/39) записан один полный
     * слот вместо пяти. В T_21_19 (123/37) и T_25_18 (127/39) записан один
     * сокращённый слот: два байта и три int32, как в UMaterialDeserializer
     * проекта CrumaTor для fileVersion меньше 129.
     * Блок +0x48, стадии, строка кода и завершающие int16 у всех трёх веток
     * совпадают. Дальше по телу сразу число уровней FMipmap.
     */
    private static Shader readShader(Bytes in, int version, int licensee) {
        boolean modern = version >= 0x82 && licensee >= 0x25;
        boolean legacy128 = version == 0x80 && licensee == 0x27;
        boolean legacy123 = version == 0x7B && licensee == 0x25
                || version == 0x7F && licensee == 0x27;
        if (!modern && !legacy128 && !legacy123) {
            throw new IllegalStateException("height texture version " + version + " licensee " + licensee);
        }
        Shader shader = new Shader();
        shader.flag0 = in.u8();
        shader.flag1 = in.u8();
        int slotCount = modern ? shader.slots.length : 1;
        for (int i = 0; i < slotCount; i++) {
            ShaderSlot slot = new ShaderSlot();
            int byteCount = legacy123 ? 2 : slot.bytes.length;
            for (int b = 0; b < byteCount; b++) {
                slot.bytes[b] = in.u8();
            }
            slot.valueA = in.i32();
            slot.valueB = in.i32();
            if (legacy123) {
                slot.valueC = in.i32();
            }
            shader.slots[i] = slot;
        }
        shader.block[2] = in.u8();
        shader.block[1] = in.u8();
        shader.block[0] = in.u8();
        shader.block[3] = in.u8();
        shader.block[6] = in.u8();
        shader.block[5] = in.u8();
        shader.block[4] = in.u8();
        shader.block[7] = in.u8();
        shader.blockA = in.i32();
        shader.blockB = in.i32();
        shader.blockC = in.i32();
        int stageCount = in.compact();
        if (stageCount < 0 || stageCount > 32) {
            throw new IllegalStateException("shader stages " + stageCount);
        }
        for (int i = 0; i < stageCount; i++) {
            Stage stage = new Stage();
            stage.name = in.text(StandardCharsets.ISO_8859_1);
            int lineCount = in.compact();
            if (lineCount < 0 || lineCount > 64) {
                throw new IllegalStateException("stage lines " + lineCount);
            }
            for (int line = 0; line < lineCount; line++) {
                stage.lines.add(in.text(StandardCharsets.ISO_8859_1));
            }
            shader.stages.add(stage);
        }
        shader.code = in.text(StandardCharsets.ISO_8859_1);
        shader.material50 = in.u16();
        shader.material52 = in.u16();
        return shader;
    }

    private static Coords coords(float[] raw) {
        Coords coords = new Coords();
        coords.origin = new Vec(raw[0], raw[1], raw[2]);
        coords.xAxis = new Vec(raw[3], raw[4], raw[5]);
        coords.yAxis = new Vec(raw[6], raw[7], raw[8]);
        coords.zAxis = new Vec(raw[9], raw[10], raw[11]);
        return coords;
    }
}
