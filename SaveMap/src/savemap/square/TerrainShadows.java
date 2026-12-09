package savemap.square;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import savemap.HouseInspect;
import savemap.MapExport;
import savemap.MapPackage;
import savemap.PackageCrypt;
import savemap.PackageReader;
import savemap.TerrainModel;
import savemap.unr.UnrJson;

/**
 * The original ATerrainInfo/UTerrainSector sun-intensity grid.
 *
 * Every TerrainSector stores eight 17x17 windows. They already contain the
 * shadows cast by trees and other actors; do not replace them with Unity shadow
 * maps or the emergency terrain-normals ray rebake. The L2IG payload is the same
 * format as Output/ExtractStoredIntensity.java, with a map-specific JSON origin.
 */
public final class TerrainShadows implements Part {
    private static final int SLOTS = 8;
    private static final int WINDOW = 17;
    private static final int CELLS = WINDOW * WINDOW;

    /** Runs only this part, preserving the other already generated square files. */
    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            throw new IllegalArgumentException("usage: TerrainShadows <map.unr> <outDir>");
        }
        Path map = Path.of(args[0]);
        Path out = Path.of(args[1]);
        Files.createDirectories(out);
        new TerrainShadows().write(Job.create(map, out, null, null, null, null));
    }

    @Override
    public Manifest write(Job job) throws Exception {
        byte[] source = Files.readAllBytes(job.map);
        PackageCrypt crypt = PackageCrypt.open(source, job.map.getFileName().toString());
        MapPackage map = PackageReader.read(crypt.decode(source), job.map.getFileName().toString());
        TerrainModel.Info info = null;
        List<TerrainModel.Sector> sectors = new ArrayList<>();
        for (MapExport export : map.exports) {
            String kind = HouseInspect.shortClass(export);
            if ("TerrainInfo".equals(kind)) {
                if (info != null) {
                    throw new IllegalStateException("more than one TerrainInfo");
                }
                info = TerrainModel.readInfo(map, export);
            } else if ("TerrainSector".equals(kind)) {
                sectors.add(TerrainModel.readSector(map, export));
            }
        }
        if (info == null || sectors.isEmpty()) {
            System.out.println("terrain shadows skipped: no TerrainInfo/TerrainSector");
            return null;
        }
        if (info.mapGridX <= 0 || info.mapGridX != info.mapGridY) {
            throw new IllegalStateException("terrain shadow grid must be square: "
                    + info.mapGridX + "x" + info.mapGridY);
        }
        int grid = info.mapGridX + 1;
        int plane = grid * grid;
        byte[][] value = new byte[SLOTS][plane];
        byte[][] valid = new byte[SLOTS][plane];
        int[][] writers = new int[SLOTS][plane];
        for (int slot = 0; slot < SLOTS; slot++) {
            Arrays.fill(writers[slot], -1);
        }

        int agree = 0;
        int disagree = 0;
        int sunSectors = 0;
        for (int index = 0; index < sectors.size(); index++) {
            TerrainModel.Sector sector = sectors.get(index);
            if (sector.sunWindows == null) {
                continue;
            }
            if (sector.sunWindows.length != SLOTS) {
                throw new IllegalStateException(sector.name + " sun slots " + sector.sunWindows.length);
            }
            sunSectors++;
            for (int slot = 0; slot < SLOTS; slot++) {
                byte[] window = sector.sunWindows[slot];
                if (window.length != CELLS) {
                    throw new IllegalStateException(sector.name + " window " + slot
                            + " cells " + window.length);
                }
                for (int cell = 0; cell < CELLS; cell++) {
                    int ly = cell / WINDOW;
                    int lx = cell - ly * WINDOW;
                    int gx = sector.offX + lx;
                    int gy = sector.offY + ly;
                    if (gx < 0 || gy < 0 || gx >= grid || gy >= grid) {
                        continue;
                    }
                    int at = gy * grid + gx;
                    int previous = writers[slot][at];
                    int next = window[cell] & 0xFF;
                    if (previous >= 0) {
                        if ((value[slot][at] & 0xFF) == next) {
                            agree++;
                        } else {
                            disagree++;
                        }
                    }
                    value[slot][at] = (byte) next;
                    valid[slot][at] = (byte) 255;
                    writers[slot][at] = index;
                }
            }
        }

        int validCells = 0;
        int zeroCells = 0;
        int changingCells = 0;
        for (int at = 0; at < plane; at++) {
            if (valid[0][at] == 0) {
                continue;
            }
            validCells++;
            int first = value[0][at] & 0xFF;
            if (first == 0) {
                zeroCells++;
            }
            boolean changing = false;
            for (int slot = 1; slot < SLOTS; slot++) {
                if ((value[slot][at] & 0xFF) != first) {
                    changing = true;
                    break;
                }
            }
            if (changing) {
                changingCells++;
            }
        }
        if (validCells == 0) {
            System.out.println("terrain shadows skipped: sectors contain no sun windows");
            return null;
        }

        float[] frame = info.frameCell;
        if (frame == null || frame.length != 12) {
            throw new IllegalStateException("TerrainInfo HeightmapToWorld frame is missing");
        }
        // HeightModel.heightmapToWorld(0,0,0): -(origin dot each frame axis).
        float originX = -(frame[0] * frame[3] + frame[1] * frame[6] + frame[2] * frame[9]);
        float originY = -(frame[0] * frame[4] + frame[1] * frame[7] + frame[2] * frame[10]);
        float cellUu = frame[3];
        if (!(cellUu > 0f) || Math.abs(frame[4]) > 0.0001f
                || Math.abs(frame[6]) > 0.0001f || Math.abs(frame[7] - cellUu) > 0.0001f) {
            throw new IllegalStateException("rotated/sheared terrain shadow grids are not supported");
        }

        Path binary = job.out.resolve("terrain-shadows.bin");
        writeBin(binary, grid, value, valid);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("kind", "terrainShadows");
        root.put("format", 1);
        root.put("source", "ATerrainInfo/UTerrainSector stored sun-intensity windows");
        root.put("binary", binary.getFileName().toString());
        root.put("binaryFormat", "L2IG version 2; per slot: float hours, intensity[grid*grid], valid[grid*grid]");
        root.put("grid", grid);
        root.put("cellUu", cellUu);
        root.put("originUu", new float[] { originX, originY });
        root.put("slots", SLOTS);
        root.put("sectors", sectors.size());
        root.put("sunSectors", sunSectors);
        root.put("validCells", validCells);
        root.put("zeroCells", zeroCells);
        root.put("changingCells", changingCells);
        root.put("overlapAgree", agree);
        root.put("overlapDisagree", disagree);
        Path json = job.out.resolve("terrain-shadows.json");
        UnrJson.write(json, root);
        System.out.printf(Locale.US,
                "terrain shadows sectors=%d sun=%d slots=%d grid=%d valid=%d changing=%d zero=%d "
                        + "overlap=%d/%d originUE=%.1f %.1f cell=%.1f file=%s%n",
                sectors.size(), sunSectors, SLOTS, grid, validCells, changingCells, zeroCells,
                agree, disagree, originX, originY, cellUu, json);
        return new Manifest("terrainShadows", json.getFileName().toString());
    }

    private static void writeBin(Path file, int grid, byte[][] value, byte[][] valid) throws Exception {
        int plane = grid * grid;
        ByteBuffer out = ByteBuffer.allocate(16 + SLOTS * (4 + plane * 2)).order(ByteOrder.LITTLE_ENDIAN);
        out.put((byte) 'L').put((byte) '2').put((byte) 'I').put((byte) 'G');
        out.putInt(2);
        out.putInt(grid);
        out.putInt(SLOTS);
        for (int slot = 0; slot < SLOTS; slot++) {
            out.putFloat((float) (24.0 * (slot + 0.5) / SLOTS));
            out.put(value[slot]);
            out.put(valid[slot]);
        }
        Files.write(file, out.array());
    }
}
