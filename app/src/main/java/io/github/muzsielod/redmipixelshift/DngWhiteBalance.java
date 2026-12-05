package io.github.muzsielod.redmipixelshift;

import java.io.IOException;
import java.util.Locale;

/** Converts DNG AsShotNeutral values into RGB gains for a supported Bayer mosaic. */
final class DngWhiteBalance {
    private DngWhiteBalance() {}

    /**
     * AsShotNeutral is ordered by ColorPlanes, not by an assumed RGB storage
     * order. CFAPlaneColor maps those planes to DNG color codes: R=0, G=1, B=2.
     * Gains are normalized so the green gain is exactly 1.0.
     */
    static double[] gainsForPlaneColors(int[] planeColors, double[] asShotNeutral)
            throws IOException {
        if (asShotNeutral == null) return new double[]{1.0, 1.0, 1.0};
        if (planeColors == null || planeColors.length != 3
                || asShotNeutral.length != planeColors.length) {
            throw new IOException("AsShotNeutral must contain one value for each of the three Bayer color planes.");
        }
        int[] planeForColor = {-1, -1, -1};
        for (int i = 0; i < planeColors.length; i++) {
            int color = planeColors[i];
            if (color < 0 || color > 2 || planeForColor[color] != -1) {
                throw new IOException("AsShotNeutral white balance requires exactly one red, green and blue CFA plane.");
            }
            planeForColor[color] = i;
        }
        int greenPlane = planeForColor[1];
        if (greenPlane < 0 || planeForColor[0] < 0 || planeForColor[2] < 0) {
            throw new IOException("AsShotNeutral white balance requires red, green and blue CFA planes.");
        }
        double neutralGreen = asShotNeutral[greenPlane];
        if (!Double.isFinite(neutralGreen) || neutralGreen <= 0) {
            throw new IOException("AsShotNeutral contains a non-positive or non-finite green value.");
        }
        double[] gains = new double[3];
        for (int color = 0; color < 3; color++) {
            double neutral = asShotNeutral[planeForColor[color]];
            if (!Double.isFinite(neutral) || neutral <= 0) {
                throw new IOException("AsShotNeutral contains a non-positive or non-finite value.");
            }
            gains[color] = neutralGreen / neutral;
            if (!Double.isFinite(gains[color]) || gains[color] <= 0) {
                throw new IOException("AsShotNeutral produced an invalid white-balance gain.");
            }
        }
        gains[1] = 1.0;
        return gains;
    }

    static String describe(double[] gains, boolean metadataPresent) {
        if (!metadataPresent) {
            return "AsShotNeutral absent; no DNG white balance was applied.";
        }
        return String.format(Locale.US,
                "AsShotNeutral white balance applied (green-normalized gains R=%.4f, G=%.4f, B=%.4f).",
                gains[0], gains[1], gains[2]);
    }
}
