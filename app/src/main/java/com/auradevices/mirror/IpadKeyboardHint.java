package com.auradevices.mirror;

/**
 * Looks for the language key and microphone on iPadOS's hardware keyboard bar.
 * Input is the bottom part of the video, normalized to a short side of 720 pixels.
 */
final class IpadKeyboardHint {
    private static final int CONTRAST = 48;

    // The microphone has a rounded capsule, an outer cradle, then a stem and foot.
    private static final int[][] MICROPHONE = {
        {-1, 0}, {1, 0},
        {-3, 3}, {2, 3}, {-3, 6}, {2, 6},
        {-5, 8}, {5, 8}, {-4, 10}, {4, 10},
        {0, 12}, {0, 14}, {-2, 14}, {2, 14},
    };

    private IpadKeyboardHint() {}

    static boolean isVisible(int[] pixels, int width, int height) {
        int[] light = new int[pixels.length];
        for (int index = 0; index < pixels.length; index++) {
            int pixel = pixels[index];
            light[index] = (54 * (pixel >> 16 & 255) + 183 * (pixel >> 8 & 255) + 19 * (pixel & 255)) >> 8;
        }

        // iPadOS pins the bar just above the home indicator. Exclude the page above it.
        for (int y = Math.max(2, height - 39); y < height - 28; y++) {
            for (int x = 26; x < width - 8; x++) {
                int base = microphoneBackground(light, width, x, y);
                if (base < 0) continue;
                int tip = light[y * width + x] - base;
                if (Math.abs(tip) < CONTRAST) continue;
                int polarity = tip > 0 ? 1 : -1;
                if (microphone(light, width, x, y, base, polarity) &&
                    languageKey(light, width, x, y, polarity)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int microphoneBackground(int[] light, int width, int x, int y) {
        int upperLeft = light[(y + 2) * width + x - 7];
        int upperRight = light[(y + 2) * width + x + 7];
        int lowerLeft = light[(y + 11) * width + x - 7];
        int lowerRight = light[(y + 11) * width + x + 7];
        int min = Math.min(Math.min(upperLeft, upperRight), Math.min(lowerLeft, lowerRight));
        int max = Math.max(Math.max(upperLeft, upperRight), Math.max(lowerLeft, lowerRight));
        return max - min <= 26 ? (upperLeft + upperRight + lowerLeft + lowerRight) / 4 : -1;
    }

    private static boolean microphone(int[] light, int width, int x, int y, int base, int polarity) {
        // A solid icon or text stroke should not match the hollow center of the capsule.
        for (int row = y + 3; row <= y + 6; row++) {
            if (polarity * (light[row * width + x] - base) >= CONTRAST) return false;
        }

        int matched = 0;
        for (int[] point : MICROPHONE) {
            if (strokeNear(light, width, x + point[0], y + point[1], base, polarity)) matched++;
        }
        return matched >= 13;
    }

    private static boolean languageKey(int[] light, int width, int micX, int micY, int polarity) {
        // A single-line field puts the badge close to the mic. Other fields add editing buttons.
        for (int x = Math.max(10, micX - 110); x <= micX - 18; x++) {
            for (int y = micY; y <= micY + 3; y++) {
                int base = (light[(y + 4) * width + x - 5] + light[(y + 4) * width + x + 5]
                    + light[(y + 8) * width + x - 5] + light[(y + 8) * width + x + 5]) / 4;
                if (strokeNear(light, width, x - 8, y + 5, base, polarity) &&
                    strokeNear(light, width, x + 8, y + 5, base, polarity) &&
                    strokeNear(light, width, x - 3, y, base, polarity) &&
                    strokeNear(light, width, x + 3, y, base, polarity) &&
                    strokeNear(light, width, x - 3, y + 11, base, polarity) &&
                    strokeNear(light, width, x + 3, y + 11, base, polarity)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean strokeNear(int[] light, int width, int x, int y, int base, int polarity) {
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (polarity * (light[(y + dy) * width + x + dx] - base) >= CONTRAST) {
                    return true;
                }
            }
        }
        return false;
    }
}
