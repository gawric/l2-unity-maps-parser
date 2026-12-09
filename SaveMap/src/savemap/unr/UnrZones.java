package savemap.unr;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import savemap.HouseInspect;
import savemap.MapExport;
import savemap.MapPackage;

/** Serialized High Elf ZoneInfo/LevelInfo lighting and distance-fog inputs. */
public final class UnrZones {
    private final MapPackage map;
    private final Map<Integer, Zone> byRef = new LinkedHashMap<>();

    public UnrZones(MapPackage map) {
        this.map = map;
        for (MapExport export : map.exports) {
            String type = HouseInspect.shortClass(export);
            if (!type.equals("LevelInfo") && !type.equals("ZoneInfo") && !type.equals("SkyZoneInfo")) {
                continue;
            }
            Zone zone = readZone(export, type);
            byRef.put(zone.ref, zone);
        }
    }

    public List<Zone> all() {
        return new ArrayList<>(byRef.values());
    }

    public Zone byRef(int ref) {
        return byRef.get(ref);
    }

    public Zone levelInfo() {
        for (Zone zone : byRef.values()) {
            if (zone.type.equals("LevelInfo")) {
                return zone;
            }
        }
        return null;
    }

    /** The saved PointRegion.Zone is the actor's authored zone; no position guess is needed. */
    public Zone forActor(HouseInspect.ParsedObject parsed, byte[] body) {
        HouseInspect.Prop region = find(parsed, "Region");
        if (region == null || region.type != 10 || !"PointRegion".equals(region.structName)
                || region.dataAt < 0 || region.dataAt + region.size > body.length) {
            return null;
        }
        MapExport slice = new MapExport();
        slice.body = Arrays.copyOfRange(body, region.dataAt, region.dataAt + region.size);
        HouseInspect.ParsedObject fields = HouseInspect.parseObject(map, slice);
        HouseInspect.Prop zone = find(fields, "Zone");
        return zone == null ? null : byRef(zone.objectRef);
    }

    /**
     * AActor::UpdateRenderData: AmbientVector + AmbientGlow, converted to bytes.
     * The subsequent High Elf Color0 stage shifts these bytes right by one.
     */
    public int[] selfAmbientColor(Zone zone, HouseInspect.ParsedObject parsed, byte[] body) {
        if (zone == null) {
            return null;
        }
        int authoredGlow = -1;
        HouseInspect.Prop glow = find(parsed, "AmbientGlow");
        if (glow != null && glow.type == 1 && glow.dataAt >= 0 && glow.dataAt < body.length) {
            authoredGlow = body[glow.dataAt] & 0xFF;
        }
        // 255 is the native animated glow, not a constant that can be baked here.
        if (authoredGlow == 255) {
            return null;
        }
        float glowScalar = authoredGlow < 0 ? 0.0f : authoredGlow / 255.0f;
        int[] result = new int[3];
        for (int i = 0; i < 3; i++) {
            float value = Math.max(0.0f, Math.min(1.0f, zone.ambientVector[i] + glowScalar));
            result[i] = (int) Math.floor(value * 255.0f);
        }
        return result;
    }

    public Map<String, Object> json(Zone zone, int slot) {
        Map<String, Object> row = new LinkedHashMap<>();
        if (slot >= 0) {
            row.put("slot", slot);
        }
        row.put("ref", zone.ref);
        row.put("name", zone.name);
        row.put("type", zone.type);
        row.put("ambientVector", zone.ambientVector);
        row.put("ambientVectorSource", zone.ambientVectorSource);
        row.put("sunAffect", zone.sunAffect);
        row.put("terrainZone", zone.terrainZone);
        row.put("distanceFog", zone.distanceFog);
        row.put("distanceFogColor", zone.distanceFogColor);
        row.put("distanceFogColorSerialized", zone.distanceFogColorSerialized);
        row.put("distanceFogStart", zone.distanceFogStart);
        row.put("distanceFogEnd", zone.distanceFogEnd);
        return row;
    }

    private Zone readZone(MapExport export, String type) {
        HouseInspect.ParsedObject parsed = HouseInspect.parseObject(map, export);
        Zone zone = new Zone();
        zone.ref = export.index + 1;
        zone.name = map.nameText(export.objectName);
        zone.type = type;
        HouseInspect.Prop ambient = find(parsed, "AmbientVector");
        if (ambient != null && ambient.type == 10 && ambient.size == 12) {
            zone.ambientVector = vector(export.body, ambient.dataAt, 0.0f);
            zone.ambientVectorSource = "SERIALIZED_MAP";
        } else {
            int brightness = byteNumber(parsed, export.body, "AmbientBrightness", 0);
            int hue = byteNumber(parsed, export.body, "AmbientHue", 0);
            int saturation = byteNumber(parsed, export.body, "AmbientSaturation", 255);
            zone.ambientVector = hsv(hue, saturation, brightness);
            zone.ambientVectorSource = "UNREAL_HSV_PROPERTIES";
        }
        zone.sunAffect = bool(parsed, "bSunAffect", true);
        zone.terrainZone = bool(parsed, "bTerrainZone", false);
        zone.distanceFog = bool(parsed, "bDistanceFog", false);
        zone.distanceFogStart = number(parsed, export.body, "DistanceFogStart", 3000.0f);
        zone.distanceFogEnd = number(parsed, export.body, "DistanceFogEnd", 8000.0f);
        HouseInspect.Prop fog = find(parsed, "DistanceFogColor");
        zone.distanceFogColorSerialized = fog != null && fog.type == 10 && fog.size == 4;
        if (zone.distanceFogColorSerialized) {
            int at = fog.dataAt;
            zone.distanceFogColor = new float[] {
                    (export.body[at + 2] & 0xFF) / 255.0f,
                    (export.body[at + 1] & 0xFF) / 255.0f,
                    (export.body[at] & 0xFF) / 255.0f
            };
        }
        return zone;
    }

    private static float[] hsv(int hue, int saturation, int brightness) {
        int h = hue & 0xFF;
        float whiten = (saturation & 0xFF) / 255.0f;
        float r = h < 86 ? (85 - h) / 85.0f : h < 171 ? 0.0f : (h - 170) / 85.0f;
        float g = h < 86 ? h / 85.0f : h < 171 ? (170 - h) / 85.0f : 0.0f;
        float b = h < 86 ? 0.0f : h < 171 ? (h - 85) / 85.0f : (255 - h) / 84.0f;
        float value = (brightness & 0xFF) / 255.0f;
        return new float[] {
                ((1.0f - r) * whiten + r) * value,
                ((1.0f - g) * whiten + g) * value,
                ((1.0f - b) * whiten + b) * value
        };
    }

    private static HouseInspect.Prop find(HouseInspect.ParsedObject parsed, String name) {
        for (HouseInspect.Prop prop : parsed.properties) {
            if (name.equals(prop.name)) {
                return prop;
            }
        }
        return null;
    }

    private static boolean bool(HouseInspect.ParsedObject parsed, String name, boolean fallback) {
        HouseInspect.Prop prop = find(parsed, name);
        return prop == null || prop.type != 3 ? fallback : prop.array;
    }

    private static int byteNumber(HouseInspect.ParsedObject parsed, byte[] body, String name, int fallback) {
        HouseInspect.Prop prop = find(parsed, name);
        return prop == null || prop.type != 1 || prop.dataAt < 0 || prop.dataAt >= body.length
                ? fallback : body[prop.dataAt] & 0xFF;
    }

    private static float number(HouseInspect.ParsedObject parsed, byte[] body, String name, float fallback) {
        HouseInspect.Prop prop = find(parsed, name);
        if (prop == null || prop.dataAt < 0) {
            return fallback;
        }
        if (prop.type == 4 && prop.dataAt + 4 <= body.length) {
            return f32(body, prop.dataAt);
        }
        if (prop.type == 1 && prop.dataAt < body.length) {
            return body[prop.dataAt] & 0xFF;
        }
        return fallback;
    }

    private static float[] vector(byte[] body, int at, float fallback) {
        if (at < 0 || at + 12 > body.length) {
            return new float[] {fallback, fallback, fallback};
        }
        return new float[] {f32(body, at), f32(body, at + 4), f32(body, at + 8)};
    }

    private static float f32(byte[] body, int at) {
        int bits = (body[at] & 0xFF) | ((body[at + 1] & 0xFF) << 8)
                | ((body[at + 2] & 0xFF) << 16) | ((body[at + 3] & 0xFF) << 24);
        return Float.intBitsToFloat(bits);
    }

    public static final class Zone {
        public int ref;
        public String name;
        public String type;
        public float[] ambientVector = new float[3];
        public String ambientVectorSource;
        public boolean sunAffect;
        public boolean terrainZone;
        public boolean distanceFog;
        public float[] distanceFogColor = {128.0f / 255.0f, 128.0f / 255.0f, 128.0f / 255.0f};
        public boolean distanceFogColorSerialized;
        public float distanceFogStart;
        public float distanceFogEnd;
    }
}
