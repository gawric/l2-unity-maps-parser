package savemap.square;

import savemap.HouseInspect;
import savemap.MapExport;
import savemap.MapPackage;
import savemap.unr.UnrObjectProperties;
import savemap.unr.UnrProperty;
import savemap.unr.UnrPropertyReader;
import savemap.unr.lighting.HighElfLightColor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Tagged Engine.Light reader with the native defaults recovered from Engine.u. */
final class SquareLights {
    private SquareLights() {
    }

    static List<SquareLight> all(MapPackage map) {
        List<SquareLight> result = new ArrayList<>();
        for (MapExport export : map.exports) {
            String actorClass = HouseInspect.shortClass(export);
            if (!"Light".equals(actorClass)) {
                continue;
            }
            UnrObjectProperties parsed = UnrPropertyReader.read(map, export);
            SquareLight light = new SquareLight();
            light.ref = export.index + 1;
            light.name = map.nameText(export.objectName);
            vector(parsed, export.body, "Location", light.location);
            rotator(parsed, export.body, "Rotation", light.rotation);
            light.brightness = number(parsed, "LightBrightness", 64.0f);
            light.radius = number(parsed, "LightRadius", 64.0f);
            light.hue = integer(parsed, "LightHue", 0);
            light.saturation = integer(parsed, "LightSaturation", 255);
            light.effect = integer(parsed, "LightEffect", 0);
            light.lightType = integer(parsed, "LightType", 1);
            light.cone = integer(parsed, "LightCone", 128);
            light.color = HighElfLightColor.plane(light.hue, light.saturation, light.brightness);
            light.corona = bool(parsed, "bCorona", false);
            light.coronaSkin = skin(map, parsed);
            light.coronaColor = HighElfLightColor.corona(light.hue, light.saturation);
            light.drawScale = number(parsed, "DrawScale", 1.0f);
            vector(parsed, export.body, "DrawScale3D", light.drawScale3D);
            light.minCoronaSize = number(parsed, "MinCoronaSize", 0.0f);
            light.maxCoronaSize = number(parsed, "MaxCoronaSize", 1000.0f);
            light.coronaRotation = number(parsed, "CoronaRotation", 0.0f);
            light.coronaRotationOffset = number(parsed, "CoronaRotationOffset", 0.0f);
            light.scaleGlow = number(parsed, "ScaleGlow", 1.0f);
            light.useOwnFinalBlend = bool(parsed, "UseOwnFinalBlend", false);
            direction(light.rotation, light.direction);
            result.add(light);
        }
        return result;
    }

    static Map<Integer, SquareLight> byRef(MapPackage map) {
        Map<Integer, SquareLight> result = new LinkedHashMap<>();
        for (SquareLight light : all(map)) {
            result.put(light.ref, light);
        }
        return result;
    }

    static float[] unityPosition(SquareLight light) {
        return new float[] { light.location[1], light.location[2], light.location[0] };
    }

    private static void direction(int[] rotation, float[] out) {
        float cp = sineTable(rotation[0] + 16384);
        float cy = sineTable(rotation[1] + 16384);
        float sy = sineTable(rotation[1]);
        float sp = sineTable(rotation[0]);
        out[0] = cp * cy;
        out[1] = cp * sy;
        out[2] = sp;
    }

    private static float sineTable(int angle) {
        int index = (angle >> 2) & 16383;
        return (float) Math.sin((double) (index * 2) * Math.PI * (1.0 / 16384.0));
    }

    private static UnrProperty find(UnrObjectProperties parsed, String name) {
        for (UnrProperty property : parsed.properties) {
            if (name.equals(property.name)) {
                return property;
            }
        }
        return null;
    }

    private static float number(UnrObjectProperties parsed, String name, float fallback) {
        UnrProperty property = find(parsed, name);
        return property == null || property.numericValue == null
                ? fallback : property.numericValue.floatValue();
    }

    private static int integer(UnrObjectProperties parsed, String name, int fallback) {
        UnrProperty property = find(parsed, name);
        return property == null || property.numericValue == null
                ? fallback : property.numericValue.intValue();
    }

    private static boolean bool(UnrObjectProperties parsed, String name, boolean fallback) {
        UnrProperty property = find(parsed, name);
        return property == null || property.boolValue == null ? fallback : property.boolValue;
    }

    private static String skin(MapPackage map, UnrObjectProperties parsed) {
        UnrProperty property = find(parsed, "Skins");
        if (property == null || property.arrayRefs.isEmpty() || property.arrayRefs.get(0) == 0) {
            return null;
        }
        return UnrPropertyReader.referenceText(map, property.arrayRefs.get(0));
    }

    private static void vector(UnrObjectProperties parsed, byte[] body, String name, float[] out) {
        UnrProperty property = find(parsed, name);
        if (property == null || property.dataAt < 0 || property.dataAt + 12 > body.length) {
            return;
        }
        for (int i = 0; i < 3; i++) {
            out[i] = Float.intBitsToFloat(i32(body, property.dataAt + i * 4));
        }
    }

    private static void rotator(UnrObjectProperties parsed, byte[] body, String name, int[] out) {
        UnrProperty property = find(parsed, name);
        if (property == null || property.dataAt < 0 || property.dataAt + 12 > body.length) {
            return;
        }
        for (int i = 0; i < 3; i++) {
            out[i] = i32(body, property.dataAt + i * 4);
        }
    }

    private static int i32(byte[] body, int at) {
        return (body[at] & 0xFF)
                | ((body[at + 1] & 0xFF) << 8)
                | ((body[at + 2] & 0xFF) << 16)
                | ((body[at + 3] & 0xFF) << 24);
    }
}
