package savemap.square;

import java.util.LinkedHashMap;
import java.util.Map;

/** High Elf Engine.Light inputs needed by the recovered FDynamicLight formula. */
final class SquareLight {
    int ref;
    String name;
    final float[] location = new float[3];
    final int[] rotation = new int[3];
    final float[] direction = new float[3];
    float brightness = 64.0f;
    float radius = 64.0f;
    int hue;
    int saturation = 255;
    int effect;
    int lightType = 1;
    int cone = 128;
    float[] color = new float[4];
    boolean corona;
    String coronaSkin;
    float[] coronaColor = new float[] { 1.0f, 1.0f, 1.0f, 1.0f };
    float drawScale = 1.0f;
    float[] drawScale3D = new float[] { 1.0f, 1.0f, 1.0f };
    float minCoronaSize;
    float maxCoronaSize = 1000.0f;
    float coronaRotation;
    float coronaRotationOffset;
    float scaleGlow = 1.0f;
    boolean useOwnFinalBlend;

    Map<String, Object> map() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("ref", ref);
        row.put("name", name);
        row.put("location", location);
        row.put("rotation", rotation);
        row.put("direction", direction);
        row.put("radius", (radius + 1.0f) * 25.0f);
        row.put("authoredRadius", radius);
        row.put("brightness", brightness);
        row.put("hue", hue);
        row.put("saturation", saturation);
        row.put("effect", effect);
        // SampleIntensity reads the High Elf runtime selector produced from LightEffect.
        row.put("type", effect);
        row.put("lightType", lightType);
        row.put("cone", cone);
        row.put("color", color);
        row.put("corona", corona);
        row.put("coronaSkin", coronaSkin);
        row.put("coronaColor", coronaColor);
        row.put("drawScale", drawScale);
        row.put("drawScale3D", drawScale3D);
        row.put("minCoronaSize", minCoronaSize);
        row.put("maxCoronaSize", maxCoronaSize);
        row.put("coronaRotation", coronaRotation);
        row.put("coronaRotationOffset", coronaRotationOffset);
        row.put("scaleGlow", scaleGlow);
        row.put("useOwnFinalBlend", useOwnFinalBlend);
        return row;
    }
}
