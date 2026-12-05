package io.github.muzsielod.redmipixelshift;

import android.graphics.Bitmap;

import java.io.IOException;

/**
 * Creates an auto-exposed diagnostic RGB preview from a validated CFA mosaic.
 *
 * The preview uses a common exposure scale and an sRGB display transfer only.
 * It deliberately does not apply white balance, camera color matrices or other
 * DNG color-rendering stages. The underlying CFA samples remain unchanged.
 */
final class DngRgbPreviewRenderer {
    private static final int HISTOGRAM_SIZE = 1 << 16;
    private static final double PREVIEW_WHITE_TARGET = 0.90;

    private DngRgbPreviewRenderer() {}

    static Bitmap render(DngMetadataInspector.Analysis analysis) throws IOException {
        if (analysis == null || analysis.mosaic == null) {
            throw new IOException("No supported CFA mosaic is available for preview rendering.");
        }
        if (analysis.blackLevel == null) {
            throw new IOException("RGB preview requires a uniform, validated BlackLevel.");
        }

        DngCfaReconstructor.Mosaic mosaic = analysis.mosaic;
        int width = mosaic.activeRight - mosaic.activeLeft;
        int height = mosaic.activeBottom - mosaic.activeTop;
        if (width <= 0 || height <= 0) throw new IOException("CFA ActiveArea is empty.");

        double black = analysis.blackLevel;
        double white = analysis.whiteLevel == null
                ? (mosaic.precision() == 16 ? 65535.0 : (1 << mosaic.precision()) - 1.0)
                : analysis.whiteLevel;
        if (!Double.isFinite(black) || !Double.isFinite(white) || white <= black) {
            throw new IOException("BlackLevel/WhiteLevel cannot define a valid preview range.");
        }

        int autoWhite = percentile995(mosaic);
        double displayWhite = Math.min(white, autoWhite);
        if (displayWhite <= black) {
            throw new IOException("The decoded CFA samples do not provide enough signal above BlackLevel.");
        }
        double scale = PREVIEW_WHITE_TARGET / (displayWhite - black);
        int[] displayLut = createDisplayLut(black, white, scale);

        Bitmap bitmap;
        try {
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError error) {
            throw new IOException("Not enough memory for a full-resolution RGB preview.", error);
        }

        try {
            DngEdgeAwareDemosaicer.process(mosaic, (y, red, green, blue) -> {
                int[] row = new int[width];
                for (int x = 0; x < width; x++) {
                    int r = clampIndex(red[x]);
                    int g = clampIndex(green[x]);
                    int b = clampIndex(blue[x]);
                    row[x] = 0xff000000 | (displayLut[r] << 16)
                            | (displayLut[g] << 8) | displayLut[b];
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

    private static int percentile995(DngCfaReconstructor.Mosaic mosaic) {
        long[] histogram = new long[HISTOGRAM_SIZE];
        long count = 0;
        for (int y = mosaic.activeTop; y < mosaic.activeBottom; y++) {
            for (int x = mosaic.activeLeft; x < mosaic.activeRight; x++) {
                int value = mosaic.sampleAt(x, y);
                histogram[value]++;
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

    private static int[] createDisplayLut(double black, double white, double scale) {
        int[] lut = new int[HISTOGRAM_SIZE];
        for (int value = 0; value < lut.length; value++) {
            double linear = (Math.min(value, white) - black) * scale;
            if (linear < 0) linear = 0;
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
