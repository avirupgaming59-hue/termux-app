package com.termux.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;

import java.io.File;
import java.io.IOException;
import java.util.Properties;

/** Creates a saturated, dark neon 256-color terminal palette from an image's dominant hues. */
public final class NeonPaletteGenerator {

    private static final int HUE_BINS = 36;
    private static final int SAMPLE_EDGE = 128;

    private NeonPaletteGenerator() { }

    public static Properties generate(File imageFile) throws IOException {
        if (imageFile == null || !imageFile.isFile()) {
            throw new IOException("Background image does not exist");
        }

        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(imageFile.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw new IOException("Unsupported or invalid image");
        }

        int sampleSize = 1;
        while (bounds.outWidth / sampleSize > SAMPLE_EDGE ||
            bounds.outHeight / sampleSize > SAMPLE_EDGE) {
            sampleSize *= 2;
        }

        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sampleSize;
        options.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap bitmap = BitmapFactory.decodeFile(imageFile.getAbsolutePath(), options);
        if (bitmap == null) throw new IOException("Unable to decode selected image");

        try {
            float[] scores = new float[HUE_BINS];
            float[] hsv = new float[3];
            int stepX = Math.max(1, bitmap.getWidth() / 64);
            int stepY = Math.max(1, bitmap.getHeight() / 64);

            for (int y = 0; y < bitmap.getHeight(); y += stepY) {
                for (int x = 0; x < bitmap.getWidth(); x += stepX) {
                    Color.colorToHSV(bitmap.getPixel(x, y), hsv);
                    if (hsv[1] < 0.34f || hsv[2] < 0.18f) continue;
                    int bin = Math.min(HUE_BINS - 1, (int) (normalizeHue(hsv[0]) / 10f));
                    scores[bin] += hsv[1] * (0.35f + 0.65f * hsv[2]);
                }
            }

            int primaryBin = bestBin(scores, null, null);
            float primaryHue = primaryBin < 0 ? 285f : primaryBin * 10f + 5f;
            int secondaryBin = bestBin(scores, primaryHue, null);
            float secondaryHue = secondaryBin < 0 ? normalizeHue(primaryHue + 180f) : secondaryBin * 10f + 5f;
            int tertiaryBin = bestBin(scores, primaryHue, secondaryHue);
            float tertiaryHue = tertiaryBin < 0 ? normalizeHue(primaryHue + 115f) : tertiaryBin * 10f + 5f;

            Properties properties = new Properties();
            properties.setProperty("background", color(primaryHue, 0.82f, 0.055f));
            properties.setProperty("foreground", color(normalizeHue(secondaryHue + 12f), 0.82f, 0.96f));
            properties.setProperty("cursor", color(normalizeHue(tertiaryHue + 8f), 0.96f, 1.0f));

            String[] ansi = new String[] {
                color(primaryHue, 0.78f, 0.055f),
                color(primaryHue, 0.96f, 0.94f),
                color(secondaryHue + 120f, 0.96f, 0.94f),
                color(primaryHue + 58f, 0.96f, 0.96f),
                color(secondaryHue + 185f, 0.96f, 0.95f),
                color(tertiaryHue, 0.96f, 0.94f),
                color(secondaryHue, 0.96f, 0.96f),
                color(tertiaryHue + 18f, 0.54f, 0.58f),
                color(primaryHue + 12f, 0.62f, 0.24f),
                color(primaryHue + 8f, 0.98f, 1.0f),
                color(secondaryHue + 118f, 0.98f, 1.0f),
                color(primaryHue + 62f, 0.98f, 1.0f),
                color(secondaryHue + 190f, 0.98f, 1.0f),
                color(tertiaryHue + 12f, 0.98f, 1.0f),
                color(secondaryHue + 8f, 0.98f, 1.0f),
                color(primaryHue + 330f, 0.98f, 0.98f)
            };
            for (int i = 0; i < ansi.length; i++) {
                properties.setProperty("color" + i, ansi[i]);
            }

            // Recolor the standard 6x6x6 xterm cube into a vivid image-tinted cube.
            int[] levels = {0, 48, 104, 164, 216, 255};
            int index = 16;
            for (int red : levels) {
                for (int green : levels) {
                    for (int blue : levels) {
                        Color.RGBToHSV(red, green, blue, hsv);
                        float hue = normalizeHue(hsv[0] * 0.42f + primaryHue * 0.58f);
                        float saturation = Math.max(0.56f, hsv[1] * 0.92f);
                        float value = 0.16f + hsv[2] * 0.78f;
                        properties.setProperty("color" + index++, color(hue, saturation, value));
                    }
                }
            }

            // Keep the 24 grayscale slots dark-to-bright but tinted; none are neutral white.
            for (int step = 0; step < 24; step++) {
                float value = 0.08f + step * 0.031f;
                float hue = normalizeHue(primaryHue + 18f + step * 1.8f);
                properties.setProperty("color" + index++, color(hue, 0.62f, value));
            }

            if (index != 256 || properties.size() != 259) {
                throw new IOException("Generated neon palette has an invalid number of colors");
            }
            return properties;
        } finally {
            if (!bitmap.isRecycled()) bitmap.recycle();
        }
    }

    private static int bestBin(float[] scores, Float avoidHueOne, Float avoidHueTwo) {
        int selected = -1;
        float highest = 0f;
        for (int i = 0; i < scores.length; i++) {
            float hue = i * 10f + 5f;
            if (avoidHueOne != null && hueDistance(hue, avoidHueOne) < 48f) continue;
            if (avoidHueTwo != null && hueDistance(hue, avoidHueTwo) < 48f) continue;
            if (scores[i] > highest) {
                highest = scores[i];
                selected = i;
            }
        }
        return selected;
    }

    private static float hueDistance(float first, float second) {
        float distance = Math.abs(normalizeHue(first) - normalizeHue(second));
        return Math.min(distance, 360f - distance);
    }

    private static float normalizeHue(float hue) {
        float result = hue % 360f;
        return result < 0f ? result + 360f : result;
    }

    private static String color(float hue, float saturation, float value) {
        int rgb = Color.HSVToColor(new float[] {
            normalizeHue(hue),
            Math.max(0f, Math.min(1f, saturation)),
            Math.max(0f, Math.min(1f, value))
        });
        return String.format(java.util.Locale.ROOT, "#%06X", (0xFFFFFF & rgb));
    }
}
