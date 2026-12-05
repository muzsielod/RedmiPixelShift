package io.github.muzsielod.redmipixelshift;

import android.graphics.Bitmap;

import java.io.IOException;

/**
 * Creates a DNG color-managed diagnostic preview.
 *
 * The validated CFA samples are black-subtracted, demosaiced, transformed
 * through the DNG forward-matrix camera-to-XYZ-D50 path, converted to linear
 * sRGB, globally exposed, and encoded with the sRGB transfer function.
 * The source CFA mosaic is never modified.
 */
final class DngRgbPreviewRenderer {
    private static final int HISTOGRAM_SIZE = 1 << 16;
    private static final double HISTOGRAM_MAX = 16.0;
    private static final double PREVIEW_WHITE_TARGET = 0.35;
    private static final double[] SRGB_LUMA = {0.2126, 0.7152, 0.0722};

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
        DngColorTransform transform = DngColorTransform.create(analysis);
        double exposureScale = findExposureScale(mosaic, black, white, transform);

        Bitmap bitmap;
        try {
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError error) {
            throw new IOException("Not enough memory for a full-resolution RGB preview.", error);
        }

        try {
            int[] row = new int[width];
            double[] linear = new double[3];
            DngEdgeAwareDemosaicer.process(mosaic, (y, red, green, blue) -> {
                for (int x = 0; x < width; x++) {
                    double r = normalizeSample(red[x], black, white);
                    double g = normalizeSample(green[x], black, white);
                    double b = normalizeSample(blue[x], black, white);
                    transform.toLinearSrgb(r, g, b, linear);
                    int sr = encodeSrgb(linear[0] * exposureScale);
                    int sg = encodeSrgb(linear[1] * exposureScale);
                    int sb = encodeSrgb(linear[2] * exposureScale);
                    row[x] = 0xff000000 | (sr << 16) | (sg << 8) | sb;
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

    private static double findExposureScale(DngCfaReconstructor.Mosaic mosaic,
            double black, double white, DngColorTransform transform) throws IOException {
        long[] histogram = new long[HISTOGRAM_SIZE];
        double[] linear = new double[3];
        try {
            DngEdgeAwareDemosaicer.process(mosaic, (y, red, green, blue) -> {
                for (int x = 0; x < red.length; x++) {
                    transform.toLinearSrgb(
                            normalizeSample(red[x], black, white),
                            normalizeSample(green[x], black, white),
                            normalizeSample(blue[x], black, white), linear);
                    double luminance = SRGB_LUMA[0] * linear[0]
                            + SRGB_LUMA[1] * linear[1] + SRGB_LUMA[2] * linear[2];
                    int bin = 0;
                    if (Double.isFinite(luminance) && luminance > 0) {
                        bin = (int) Math.min(HISTOGRAM_SIZE - 1,
                                Math.floor(Math.min(HISTOGRAM_MAX, luminance)
                                        * (HISTOGRAM_SIZE - 1) / HISTOGRAM_MAX));
                    }
                    histogram[bin]++;
                }
            });
        } catch (IOException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IOException("Unable to measure exposure after DNG color conversion.", e);
        }

        long count = 0;
        long positiveCount = 0;
        for (int i = 0; i < histogram.length; i++) {
            count += histogram[i];
            if (i > 0) positiveCount += histogram[i];
        }
        if (count == 0 || positiveCount == 0) {
            throw new IOException("DNG color conversion produced no positive finite luminance.");
        }
        long rank = Math.max(1L, (long) Math.ceil(count * 0.995));
        long cumulative = 0;
        int percentile = 0;
        for (; percentile < histogram.length; percentile++) {
            cumulative += histogram[percentile];
            if (cumulative >= rank) break;
        }
        double whitePoint = percentile * HISTOGRAM_MAX / (HISTOGRAM_SIZE - 1);
        if (!Double.isFinite(whitePoint) || whitePoint <= 1e-8) {
            throw new IOException("DNG color conversion produced an unusably dark preview.");
        }
        return PREVIEW_WHITE_TARGET / whitePoint;
    }

    private static double normalizeSample(double sample, double black, double white) {
        if (!Double.isFinite(sample)) return 0.0;
        return Math.max(0.0, Math.min(white - black, sample - black));
    }

    private static int encodeSrgb(double linear) {
        if (!Double.isFinite(linear) || linear <= 0) return 0;
        if (linear > 1) linear = 1;
        double encoded = linear <= 0.0031308
                ? 12.92 * linear
                : 1.055 * Math.pow(linear, 1.0 / 2.4) - 0.055;
        return (int) Math.round(Math.max(0.0, Math.min(1.0, encoded)) * 255.0);
    }
}
