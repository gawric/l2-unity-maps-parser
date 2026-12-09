package savemap.unr.lighting;

/**
 * High Elf light FPlane: UnrealHsv(hue, saturation, 255) * LightBrightness / 255.
 * Confirmed against the live GetLightColor captures from 20_18_Classic.
 */
public final class HighElfLightColor {
    private HighElfLightColor() {
    }

    /** Returns native plane order X=red, Y=green, Z=blue, W=brightness/255. */
    public static float[] plane(int hue, int saturation, float brightness) {
        float[] base = base(hue, saturation);
        float lightness = 1.4f;
        float gain = (float) (((double) 0.7f / (Math.sqrt(lightness) + (double) 0.01f)) * lightness);
        gain = Math.max(0.0f, Math.min(1.0f, gain));
        float scale = gain * brightness / 255.0f;
        return new float[] {
                base[0] * scale,
                base[1] * scale,
                base[2] * scale,
                brightness / 255.0f
        };
    }

    /** Corona uses the unscaled Unreal HSV color; LightBrightness and light gain do not apply. */
    public static float[] corona(int hue, int saturation) {
        return base(hue, saturation);
    }

    private static float[] base(int hue, int saturation) {
        int h = hue & 0xFF;
        float whiten = (saturation & 0xFF) / 255.0f;
        float r = h < 86 ? (85 - h) / 85.0f : h < 171 ? 0.0f : (h - 170) / 85.0f;
        float g = h < 86 ? h / 85.0f : h < 171 ? (170 - h) / 85.0f : 0.0f;
        float b = h < 86 ? 0.0f : h < 171 ? (h - 85) / 85.0f : (255 - h) / 84.0f;
        return new float[] {
                (1.0f - r) * whiten + r,
                (1.0f - g) * whiten + g,
                (1.0f - b) * whiten + b,
                1.0f
        };
    }
}
