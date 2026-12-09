package savemap;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Terrain квадрата 17_25 — не один объект.
 *
 * TerrainInfo — актёр со слоями, масштабом и ссылкой на карту высот.
 * Свойства занимают большую часть тела: слои, маски квадов, TIntMap.
 * Хвост после None — ссылки на секторы, две рамки из четырёх векторов,
 * сетка цветов 256 на 256 и два размера карты света. Высоты в хвосте нет.
 *
 * TerrainSector — один кусок сетки, обычно 16 на 16 клеток.
 * Высоты вершин в секторе нет. Их читает и меняет HeightModel:
 * текстура TerrainMap и Z рамки сектора bound2 и bound5.
 * В секторе лежат: ссылка на TerrainInfo, положение куска, рамка из 6 float и байта,
 * вложения декора, флаг тени и 8 окон по 289 байт, затем 32 коротких числа
 * и массив коротких чисел. То, что эта схема не разобрала, остаётся unrTail.
 *
 *   javac -encoding UTF-8 -d out src/savemap/*.java
 *   java -cp out savemap.TerrainModel
 */
public final class TerrainModel {
    private static final int QUAD_ROW = 32;

    private TerrainModel() {
    }

    /** Актёр земли. Слои и масштаб — его свойства, не отдельные файлы. */
    public static final class Info {
        public String name;
        public int exportIndex;
        /** Сколько байт занимают свойства, включая None. */
        public int propertyEnd;
        /** 256 ссылок на TerrainSector. Номер в списке — строка сектора, затем столбец. */
        public int[] sectorRefs;
        /** Сколько секторов по X и по Y. На 17_25 это 16 и 16. */
        public int sectorGridX;
        public int sectorGridY;
        /** Четыре вектора. Шаг второй и третьей пары — 128, последний Z — масштаб высоты. */
        public float[] frameCell;
        /** Четыре вектора. Первый — угол квадрата, шаг по X и Y — 1/128. */
        public float[] frameMap;
        /** Стороны сетки цветов. На 17_25 это 256 и 256. */
        public int mapGridX;
        public int mapGridY;
        /**
         * Цвет каждой клетки сетки, 4 байта. Клиент пишет их в порядке
         * память+2, память+1, память+0, память+3. Четвёртый байт диска — 255.
         */
        public byte[] quadColors;
        /** Ссылки на объекты после цветов. На 17_25 список пустой. */
        public int[] linkedRefs;
        /** Те же 512 на 512, что у свойств LightMapWidth и LightMapHeight. */
        public int lightMapWidth;
        public int lightMapHeight;
        /** Байты хвоста, которые схема выше не забрала. */
        public byte[] unrTail = new byte[0];
        public final List<String> properties = new ArrayList<>();
    }

    /** Один из 256 кусков. offX и offY — клетка на общей сетке 256 на 256. */
    public static final class Sector {
        public String name;
        public int exportIndex;
        public int propertyEnd;
        /** Ссылка на TerrainInfo, компактное число. */
        public int terrainRef;
        public int sizeX;
        public int sizeY;
        public int offX;
        public int offY;
        /** Рамка куска: минимум XYZ, затем максимум XYZ, затем один байт. */
        public float bound0;
        public float bound1;
        public float bound2;
        public float bound3;
        public float bound4;
        /** Потолок куска: максимальная мировая Z его вершин. */
        public float bound5;
        public int boundByte;
        public final List<Extra> extras = new ArrayList<>();
        /** 0 — окон тени нет. Иначе дальше лежит число окон, и оно должно быть 8. */
        public int sunFlag;
        public int sunSlots;
        /** Восемь окон по 17 на 17. Час слота 1.5, 4.5, … 22.5. */
        public byte[][] sunWindows;
        /** Смещение каждого окна в теле сектора. Длина окна в это число не входит. */
        public int[] sunAt;
        /** 32 коротких числа после окон. В клиенте это таблица по смещению +0xEC. */
        public int[] quadRow;
        /** 256 коротких чисел, таблица 16×16. sizeX и sizeY говорят, какая часть живая. */
        public int[] quadList;
        /** Байты, которые схема выше не забрала. Пустой массив — сектор разобран целиком. */
        public byte[] unrTail = new byte[0];
    }

    /** Вложение декора внутри сектора: ссылка на объект и его байты. */
    public static final class Extra {
        public int objectRef;
        public byte[] bytes;
    }

    public static void main(String[] args) throws Exception {
        Path in = Path.of(args.length > 0 ? args[0] : "17_25_Classic.unr");
        Path reportPath = Path.of("out", "terrain-model.txt");
        byte[] source = Files.readAllBytes(in);
        PackageCrypt crypt = PackageCrypt.open(source, in.getFileName().toString());
        MapPackage map = PackageReader.read(crypt.decode(source), in.getFileName().toString());

        Info info = null;
        List<Sector> sectors = new ArrayList<>();
        for (MapExport export : map.exports) {
            String kind = HouseInspect.shortClass(export);
            if ("TerrainInfo".equals(kind)) {
                info = readInfo(map, export);
            } else if ("TerrainSector".equals(kind)) {
                sectors.add(readSector(map, export));
            }
        }
        if (info == null) {
            throw new IllegalStateException("no TerrainInfo");
        }

        int whole = 0;
        int withSun = 0;
        int extras = 0;
        int minOffX = Integer.MAX_VALUE;
        int minOffY = Integer.MAX_VALUE;
        int maxOffX = Integer.MIN_VALUE;
        int maxOffY = Integer.MIN_VALUE;
        int list256 = 0;
        int edge = 0;
        Sector sample = sectors.get(0);
        for (Sector sector : sectors) {
            if (sector.unrTail.length == 0) {
                whole++;
            }
            if (sector.sunWindows != null) {
                withSun++;
            }
            extras += sector.extras.size();
            if (sector.quadList != null && sector.quadList.length == 256) {
                list256++;
            }
            if (sector.sizeX != 16 || sector.sizeY != 16) {
                edge++;
            }
            minOffX = Math.min(minOffX, sector.offX);
            minOffY = Math.min(minOffY, sector.offY);
            maxOffX = Math.max(maxOffX, sector.offX);
            maxOffY = Math.max(maxOffY, sector.offY);
            if ("TerrainSector0".equals(sector.name) || sample.unrTail.length > 0 && sector.unrTail.length == 0) {
                sample = sector;
            }
        }

        StringBuilder report = new StringBuilder();
        report.append("source=").append(in.toAbsolutePath()).append('\n');
        report.append("terrainInfo=").append(info.name)
                .append(" index=").append(info.exportIndex)
                .append(" propertyEnd=").append(info.propertyEnd)
                .append(" unrTail=").append(info.unrTail.length).append('\n');
        for (String line : info.properties) {
            report.append("  ").append(line).append('\n');
        }
        report.append("sectors=").append(sectors.size())
                .append(" whole=").append(whole)
                .append(" withSun=").append(withSun)
                .append(" extras=").append(extras)
                .append(" list256=").append(list256)
                .append(" edge=").append(edge).append('\n');
        int order = 0;
        java.util.Map<Integer, Sector> byExport = new java.util.HashMap<>();
        for (Sector sector : sectors) {
            byExport.put(sector.exportIndex, sector);
        }
        int step = info.mapGridX / info.sectorGridX;
        for (int i = 0; i < info.sectorRefs.length; i++) {
            Sector sector = byExport.get(info.sectorRefs[i] - 1);
            if (sector != null && sector.offY / step * info.sectorGridX + sector.offX / step == i) {
                order++;
            }
        }
        int[] channelMin = {255, 255, 255, 255};
        int[] channelMax = {0, 0, 0, 0};
        for (int i = 0; i < info.quadColors.length; i += 4) {
            int[] mem = {
                    info.quadColors[i + 2] & 0xFF,
                    info.quadColors[i + 1] & 0xFF,
                    info.quadColors[i] & 0xFF,
                    info.quadColors[i + 3] & 0xFF
            };
            for (int ch = 0; ch < 4; ch++) {
                channelMin[ch] = Math.min(channelMin[ch], mem[ch]);
                channelMax[ch] = Math.max(channelMax[ch], mem[ch]);
            }
        }
        report.append("native sectorRefs=").append(info.sectorRefs.length)
                .append(" order=").append(order)
                .append(" sectorGrid=").append(info.sectorGridX).append('x').append(info.sectorGridY)
                .append(" mapGrid=").append(info.mapGridX).append('x').append(info.mapGridY)
                .append(" linkedRefs=").append(info.linkedRefs.length)
                .append(" lightMap=").append(info.lightMapWidth).append('x').append(info.lightMapHeight)
                .append('\n');
        report.append("native frameCell=").append(vectors(info.frameCell)).append('\n');
        report.append("native frameMap=").append(vectors(info.frameMap)).append('\n');
        report.append(String.format(Locale.US,
                "native quadColors=%d mem=%d..%d,%d..%d,%d..%d,%d..%d%n",
                info.quadColors.length / 4,
                channelMin[0], channelMax[0], channelMin[1], channelMax[1],
                channelMin[2], channelMax[2], channelMin[3], channelMax[3]));
        report.append("offX=").append(minOffX).append("..").append(maxOffX)
                .append(" offY=").append(minOffY).append("..").append(maxOffY).append('\n');
        report.append(String.format(Locale.US,
                "sample %s size=%d,%d off=%d,%d bounds=(%.1f %.1f %.1f)-(%.1f %.1f %.1f) byte=%d flag=%d slots=%d quadRow=%d quadList=%d unrTail=%d%n",
                sample.name, sample.sizeX, sample.sizeY, sample.offX, sample.offY,
                sample.bound0, sample.bound1, sample.bound2, sample.bound3, sample.bound4, sample.bound5,
                sample.boundByte, sample.sunFlag, sample.sunSlots,
                sample.quadRow == null ? 0 : sample.quadRow.length,
                sample.quadList == null ? 0 : sample.quadList.length,
                sample.unrTail.length));
        if (sample.unrTail.length > 0) {
            report.append("sampleTail=");
            int shown = Math.min(sample.unrTail.length, 24);
            for (int i = 0; i < shown; i++) {
                if (i > 0) {
                    report.append(' ');
                }
                report.append(String.format("%02X", sample.unrTail[i]));
            }
            report.append('\n');
        }
        Files.writeString(reportPath, report.toString());
        System.out.print(report);
    }

    public static Info readInfo(MapPackage map, MapExport export) {
        HouseInspect.ParsedObject props = HouseInspect.parseObject(map, export);
        Info info = new Info();
        info.name = map.nameText(export.objectName);
        info.exportIndex = export.index;
        info.propertyEnd = props.propEnd;
        readNative(map, info, export.body, props.propEnd);
        for (HouseInspect.Prop prop : props.properties) {
            StringBuilder line = new StringBuilder();
            line.append(prop.name);
            if (prop.array && prop.type != 3) {
                line.append('[').append(prop.arrayIndex).append(']');
            }
            line.append(" type=").append(prop.type).append(" size=").append(prop.size);
            if (prop.structName != null) {
                line.append(" struct=").append(prop.structName);
            }
            if (prop.type == 5 || prop.type == 8) {
                line.append(" -> ").append(HouseInspect.refText(map, prop.objectRef));
            }
            info.properties.add(line.toString());
        }
        return info;
    }

    /**
     * Хвост ATerrainInfo::Serialize. Общая часть совпадает с CrumaTor:
     * секторы, их сетка, две системы координат и размеры карты высот.
     * Версия 123/35 карты 20_10 заканчивается после цветов квадов;
     * версия 133/40 дополнительно хранит linkedRefs и размеры lightmap.
     */
    private static void readNative(MapPackage map, Info info, byte[] body, int at) {
        Bytes in = new Bytes(body);
        in.pos = at;
        info.sectorRefs = readRefs(map, in, "sectorRefs");
        info.sectorGridX = in.i32();
        info.sectorGridY = in.i32();
        info.frameCell = readFloats(in, 12);
        info.frameMap = readFloats(in, 12);
        info.mapGridX = in.i32();
        info.mapGridY = in.i32();
        int colors = in.compact();
        if (colors != info.mapGridX * info.mapGridY || in.remaining() < colors * 4) {
            throw new IllegalStateException("quad colors " + colors);
        }
        info.quadColors = in.take(colors * 4);
        info.linkedRefs = new int[0];
        if (in.remaining() > 0) {
            info.linkedRefs = readRefs(map, in, "linkedRefs");
            if (in.remaining() < 8) {
                throw new IllegalStateException("terrain lightmap tail " + in.remaining());
            }
            info.lightMapWidth = in.i32();
            info.lightMapHeight = in.i32();
        }
        if (in.remaining() > 0) {
            info.unrTail = in.take(in.remaining());
        }
        if (info.sectorRefs.length != info.sectorGridX * info.sectorGridY) {
            throw new IllegalStateException("sector grid " + info.sectorGridX + "x" + info.sectorGridY
                    + " holds " + info.sectorRefs.length);
        }
    }

    private static int[] readRefs(MapPackage map, Bytes in, String name) {
        int count = in.compact();
        if (count < 0 || count > map.exports.size()) {
            throw new IllegalStateException(name + " count " + count);
        }
        int[] refs = new int[count];
        for (int i = 0; i < count; i++) {
            int ref = in.compact();
            if (ref > map.exports.size() || ref < -map.imports.size()) {
                throw new IllegalStateException(name + " ref " + ref);
            }
            refs[i] = ref;
        }
        return refs;
    }

    private static float[] readFloats(Bytes in, int count) {
        float[] values = new float[count];
        for (int i = 0; i < count; i++) {
            values[i] = Float.intBitsToFloat(in.i32());
        }
        return values;
    }

    private static String vectors(float[] values) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < values.length; i += 3) {
            if (i > 0) {
                text.append(" | ");
            }
            text.append(String.format(Locale.US, "(%.6g %.6g %.6g)", values[i], values[i + 1], values[i + 2]));
        }
        return text.toString();
    }

    public static Sector readSector(MapPackage map, MapExport export) {
        HouseInspect.ParsedObject props = HouseInspect.parseObject(map, export);
        Bytes in = new Bytes(export.body);
        in.pos = props.propEnd;
        Sector sector = new Sector();
        sector.name = map.nameText(export.objectName);
        sector.exportIndex = export.index;
        sector.propertyEnd = props.propEnd;
        sector.terrainRef = in.compact();
        sector.sizeX = in.i32();
        sector.sizeY = in.i32();
        sector.offX = in.i32();
        sector.offY = in.i32();
        sector.bound0 = Float.intBitsToFloat(in.i32());
        sector.bound1 = Float.intBitsToFloat(in.i32());
        sector.bound2 = Float.intBitsToFloat(in.i32());
        sector.bound3 = Float.intBitsToFloat(in.i32());
        sector.bound4 = Float.intBitsToFloat(in.i32());
        sector.bound5 = Float.intBitsToFloat(in.i32());
        sector.boundByte = in.u8();
        int extraCount = in.compact();
        if (extraCount < 0 || extraCount > 64) {
            throw new IllegalStateException(sector.name + " extra count " + extraCount);
        }
        for (int i = 0; i < extraCount; i++) {
            Extra extra = new Extra();
            extra.objectRef = in.compact();
            int length = in.compact();
            if (length < 0 || in.pos + length > export.body.length) {
                throw new IllegalStateException(sector.name + " extra length " + length);
            }
            extra.bytes = in.take(length);
            sector.extras.add(extra);
        }
        sector.sunFlag = in.i32();
        if (sector.sunFlag != 0) {
            sector.sunSlots = in.i32();
            if (sector.sunSlots != 8) {
                throw new IllegalStateException(sector.name + " sun slots " + sector.sunSlots);
            }
            sector.sunWindows = new byte[8][];
            sector.sunAt = new int[8];
            for (int slot = 0; slot < 8; slot++) {
                int length = in.compact();
                if (length != 289 || in.pos + length > export.body.length) {
                    throw new IllegalStateException(sector.name + " window " + slot + " length " + length);
                }
                sector.sunAt[slot] = in.pos;
                sector.sunWindows[slot] = in.take(length);
            }
        }
        if (in.remaining() >= QUAD_ROW * 2) {
            sector.quadRow = new int[QUAD_ROW];
            for (int i = 0; i < QUAD_ROW; i++) {
                sector.quadRow[i] = in.u16();
            }
        }
        if (in.remaining() > 0) {
            int mark = in.pos;
            int count = in.compact();
            if (count >= 0 && in.pos + count * 2 == export.body.length) {
                sector.quadList = new int[count];
                for (int i = 0; i < count; i++) {
                    sector.quadList[i] = in.u16();
                }
            } else {
                in.pos = mark;
                sector.unrTail = in.take(in.remaining());
            }
        }
        return sector;
    }
}
