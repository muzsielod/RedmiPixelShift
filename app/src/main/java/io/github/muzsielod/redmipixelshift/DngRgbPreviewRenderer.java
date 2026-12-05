package io.github.muzsielod.redmipixelshift;

import android.graphics.Bitmap;

import java.io.IOException;

/**
 * Creates an auto-exposed diagnostic RGB preview from a validated CFA mosaic.
 *
 * The preview applies DNG AsShotNeutral white balance, a common auto-exposure
 * scale and an sRGB display transfer. Camera color matrices are not yet applied.
 * The underlying CFA samples remain unchanged.
 */
final class DngRgbPreviewRenderer {
    private static final int HISTOGRAM_SIZE = 1 << 16;
    private static final double PREVIEW_WHITE_TARGET = 0.90;

    private DngRgbPreviewRenderer() {}

    static Bitmap render(DngMetadataInspector.Analysis analysis) throws IOException {
        if (analysis == null || analysis.mosaic == null) {
            throw new IOException("No supported CFA mosaic is available for preview rendering.");
        }
        if (analysis.blackLevel == null || analysis.whiteLevel == null) {
            throw new IOException("RGB preview requires uniform BlackLevel, a single WhiteLevel, no linearization/delta levels and no unprocessed DNG opcodes.");
        }

        DngCfaReconstructor.Mosaic mosaic = analysis.mosaic;
        int width = mosaic.activeRight - mosaic.activeLeft;
        int height = mosaic.activeBottom - mosaic.activeTop;
        if (width <= 0 || height <= 0) throw new IOException("CFA ActiveArea is empty.");

        double black = analysis.blackLevel;
        double white = analysis.whiteLevel;
        if (!Double.isFinite(black) || !Double.isFinite(white) || white <= black) {
            throw new IOException("BlackLevel/WhiteLevel cannot define a valid preview range.");
        }

        double[] wbGains = DngWhiteBalance.gainsForPlaneColors(
                mosaic.planeColors, analysis.asShotNeutral);
        double autoWhite = percentile995(mosaic, black, wbGains);
        double displayWhite = Math.min(white - black, autoWhite);
        if (!Double.isFinite(displayWhite) || displayWhite <= 0) {
            throw new IOException("The decoded CFA samples do not provide enough signal above BlackLevel after white balance.");
        }
        double scale = PREVIEW_WHITE_TARGET / displayWhite;
        int[][] displayLuts = new int[3][];
        for (int color = 0; color < 3; color++) {
            displayLuts[color] = createDisplayLut(black, white, wbGains[color], scale);
        }

        Bitmap bitmap;
        try {
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError error) {
            throw new IOException("Not enough memory for a full-resolution RGB preview.", error);
        }

        try {
            int[] row = new int[width];
            DngEdgeAwareDemosaicer.process(mosaic, (y, red, green, blue) -> {
                for (int x = 0; x < width; x++) {
                    int r = clampIndex(red[x]);
                    int g = clampIndex(green[x]);
                    int b = clampIndex(blue[x]);
                    row[x] = 0xff000000 | (displayLuts[0][r] << 16)
                            | (displayLuts[1][g] << 8) | displayLuts[2][b];
                }
                bitmap.setPixels(row, 0, width, 0, y, width, 1);
            });
            return bitmap;
        } catch (IOException | RuntimeException | OutOfMemoryError error) {
            bitmap.recycle();
            if (error instanceof IOException) throw (IOException) error;
            throw new IOException("RGB preview rendering failed: " + error.getMessage(), error);
        }
    }

    private static double percentile995(DngCfaReconstructor.Mosaic mosaic,
            double black, double[] wbGains) {
        long[] histogram = new long[HISTOGRAM_SIZE];
        long count = 0;
        for (int y = mosaic.activeTop; y < mosaic.activeBottom; y++) {
            for (int x = mosaic.activeLeft; x < mosaic.activeRight; x++) {
                int color = mosaic.cfaColorAt(x, y);
                double corrected = Math.max(0.0, (mosaic.sampleAt(x, y) - black) * wbGains[color]);
                int bin = clampIndex(corrected);
                histogram[bin]++;
                count++;
            }
        }
        long rank = Math.max(1L, (long) Math.ceil(count * 0.995));
        long cumulative = 0;
        for (int value = 0; value < histogram.length; value++) {
            cumulative += histogram[value];
            if (cumulative >= rank) return value;
        }
        return HISTOGRAM_SIZE - 1;
    }

    private static int[] createDisplayLut(double black, double white,
            double whiteBalanceGain, double scale) {
        int[] lut = new int[HISTOGRAM_SIZE];
        double channelWhite = (white - black) * whiteBalanceGain;
        for (int value = 0; value < lut.length; value++) {
            double linear = Math.min(Math.max(0.0, (value - black) * whiteBalanceGain),
                    channelWhite) * scale;
            if (linear > 1) linear = 1;
            double srgb = linear <= 0.0031308
                    ? 12.92 * linear
                    : 1.055 * Math.pow(linear, 1.0 / 2.4) - 0.055;
            lut[value] = (int) Math.round(Math.max(0, Math.min(1, srgb)) * 255.0);
        }
        return lut;
    }

    private static int clampIndex(double value) {
        if (!Double.isFinite(value) || value <= 0) return 0;
        if (value >= 65535) return 65535;
        return (int) Math.round(value);
    }
}
