package io.github.muzsielod.redmipixelshift;

import java.io.IOException;
import java.util.Locale;

/**
 * Reconstructs a DNG CFA raster only when the SOF3 row geometry gives an
 * unambiguous row-interleaved mapping to the TIFF raster.
 *
 * The JPEG components are not RGB channels. Their scan-order samples are
 * interleaved across each decoded row, then the DNG CFAPattern identifies
 * the color-plane index at each stored raster coordinate.
 */
final class DngCfaReconstructor {
    private static final int HISTOGRAM_SIZE = 1 << 16;
    private static final int MAX_REPEAT_CELLS = 32;

    private DngCfaReconstructor() {}

    static Mosaic reconstruct(DngLosslessJpegDecoder.Decoded decoded,
            int width, int height, int bitsPerSample, int samplesPerPixel,
            int photometricInterpretation, int cfaLayout,
            long[] repeatPatternDim, long[] cfaPattern, long[] planeColors,
            long[] activeArea) throws IOException {
        if (decoded == null) throw new IOException("Decoded SOF3 frame is missing.");
        if (width <= 0 || height <= 0) throw new IOException("Invalid TIFF raster dimensions.");
        if (photometricInterpretation != 32803) {
            throw new IOException("PhotometricInterpretation is not CFA (32803).");
        }
        if (samplesPerPixel != 1) {
            throw new IOException("Only single-sample CFA rasters are supported.");
        }
        if (bitsPerSample != decoded.precision) {
            throw new IOException("TIFF BitsPerSample does not match SOF3 precision.");
        }
        if (cfaLayout != 1) {
            throw new IOException("Only rectangular CFA layout (CFALayout=1) is supported.");
        }
        if (decoded.components < 1 || decoded.components > 4) {
            throw new IOException("SOF3 component count is outside the supported 1..4 range.");
        }
        if ((long) decoded.width * decoded.components != width || decoded.height != height) {
            throw new IOException("SOF3 geometry does not describe row-interleaved TIFF rows: "
                    + decoded.width + "x" + decoded.height + "x" + decoded.components
                    + " cannot map to " + width + "x" + height + ".");
        }
        long expectedSamples = (long) width * height;
        long decodedSamples = (long) decoded.width * decoded.height * decoded.components;
        if (expectedSamples != decodedSamples) {
            throw new IOException("Decoded sample count does not equal the TIFF CFA raster sample count.");
        }

        if (repeatPatternDim == null || repeatPatternDim.length != 2) {
            throw new IOException("CFARepeatPatternDim must contain exactly two values.");
        }
        int repeatRows = checkedPositive(repeatPatternDim[0], "CFA repeat rows");
        int repeatCols = checkedPositive(repeatPatternDim[1], "CFA repeat columns");
        if ((long) repeatRows * repeatCols > MAX_REPEAT_CELLS) {
            throw new IOException("CFA repeat pattern exceeds the 32-cell safety limit.");
        }
        if (cfaPattern == null || cfaPattern.length != repeatRows * repeatCols) {
            throw new IOException("CFAPattern length does not match CFARepeatPatternDim.");
        }
        if (planeColors == null || planeColors.length < 1 || planeColors.length > 4) {
            throw new IOException("CFAPlaneColor must contain between one and four plane colors.");
        }

        int[] pattern = new int[cfaPattern.length];
        int[] colors = new int[planeColors.length];
        for (int i = 0; i < cfaPattern.length; i++) {
            if (cfaPattern[i] < 0 || cfaPattern[i] >= planeColors.length) {
                throw new IOException("CFAPattern references a missing CFAPlaneColor entry.");
            }
            pattern[i] = (int) cfaPattern[i];
        }
        for (int i = 0; i < planeColors.length; i++) {
            if (planeColors[i] < 0 || planeColors[i] > 7) {
                throw new IOException("CFAPlaneColor contains a color code outside the DNG 0..7 range.");
            }
            colors[i] = (int) planeColors[i];
        }

        int activeTop = 0;
        int activeLeft = 0;
        int activeBottom = height;
        int activeRight = width;
        if (activeArea != null && activeArea.length != 0) {
            if (activeArea.length != 4) {
                throw new IOException("ActiveArea must contain top, left, bottom and right.");
            }
            activeTop = checkedNonNegative(activeArea[0], "ActiveArea top");
            activeLeft = checkedNonNegative(activeArea[1], "ActiveArea left");
            activeBottom = checkedNonNegative(activeArea[2], "ActiveArea bottom");
            activeRight = checkedNonNegative(activeArea[3], "ActiveArea right");
            if (activeTop >= activeBottom || activeLeft >= activeRight
                    || activeBottom > height || activeRight > width) {
                throw new IOException("ActiveArea is outside the TIFF raster or has no area.");
            }
        }

        return new Mosaic(decoded, width, height, repeatRows, repeatCols,
                pattern, colors, activeTop, activeLeft, activeBottom, activeRight);
    }

    static void appendPlaneStatistics(StringBuilder out, Mosaic mosaic,
            Double blackLevel, Double whiteLevel, boolean thresholdsComparable) {
        int planeCount = mosaic.planeColors.length;
        long[][] histograms = new long[planeCount][HISTOGRAM_SIZE];
        long[] counts = new long[planeCount];
        long[] sums = new long[planeCount];
        long[] belowBlack = new long[planeCount];
        long[] withinRange = new long[planeCount];
        long[] aboveWhite = new long[planeCount];
        int[] minima = new int[planeCount];
        int[] maxima = new int[planeCount];
        for (int i = 0; i < planeCount; i++) {
            minima[i] = Integer.MAX_VALUE;
            maxima[i] = Integer.MIN_VALUE;
        }

        for (int y = mosaic.activeTop; y < mosaic.activeBottom; y++) {
            for (int x = mosaic.activeLeft; x < mosaic.activeRight; x++) {
                int plane = mosaic.cfaPlaneIndexAt(x, y);
                int value = mosaic.sampleAt(x, y);
                histograms[plane][value]++;
                counts[plane]++;
                sums[plane] += value;
                if (value < minima[plane]) minima[plane] = value;
                if (value > maxima[plane]) maxima[plane] = value;
                if (thresholdsComparable) {
                    if (value < blackLevel) belowBlack[plane]++;
                    else if (value > whiteLevel) aboveWhite[plane]++;
                    else withinRange[plane]++;
                }
            }
        }

        for (int plane = 0; plane < planeCount; plane++) {
            if (counts[plane] == 0) continue;
            out.append("CFA plane ").append(plane)
                    .append(" (CFAPlaneColor=").append(mosaic.planeColors[plane])
                    .append(", ").append(colorName(mosaic.planeColors[plane])).append(")")
                    .append(" statistics: count=").append(counts[plane])
                    .append(", min=").append(minima[plane])
                    .append(", max=").append(maxima[plane])
                    .append(", mean=").append(String.format(Locale.US, "%.2f",
                            sums[plane] / (double) counts[plane]))
                    .append(", nearest-rank percentiles: p0.1=")
                    .append(percentile(histograms[plane], counts[plane], 0.1))
                    .append(", p1=").append(percentile(histograms[plane], counts[plane], 1.0))
                    .append(", p50=").append(percentile(histograms[plane], counts[plane], 50.0))
                    .append(", p99=").append(percentile(histograms[plane], counts[plane], 99.0))
                    .append(", p99.9=").append(percentile(histograms[plane], counts[plane], 99.9))
                    .append('\n');
            if (thresholdsComparable) {
                out.append("  Black/white distribution [")
                        .append(String.format(Locale.US, "%.3f", blackLevel)).append("..")
                        .append(String.format(Locale.US, "%.3f", whiteLevel)).append("]: below=")
                        .append(belowBlack[plane]).append(", within=").append(withinRange[plane])
                        .append(", above=").append(aboveWhite[plane]).append('\n');
            } else {
                out.append("  Black/white distribution: NOT EVALUATED — levels are not safely comparable.\n");
            }
        }
    }

    private static int percentile(long[] histogram, long count, double percentile) {
        long rank = Math.max(1L, (long) Math.ceil(count * percentile / 100.0));
        long cumulative = 0;
        for (int value = 0; value < histogram.length; value++) {
            cumulative += histogram[value];
            if (cumulative >= rank) return value;
        }
        return histogram.length - 1;
    }

    private static int checkedPositive(long value, String label) throws IOException {
        if (value <= 0 || value > Integer.MAX_VALUE) throw new IOException("Invalid " + label + ".");
        return (int) value;
    }

    private static int checkedNonNegative(long value, String label) throws IOException {
        if (value < 0 || value > Integer.MAX_VALUE) throw new IOException("Invalid " + label + ".");
        return (int) value;
    }

    private static String colorName(int color) {
        switch (color) {
            case 0: return "Red";
            case 1: return "Green";
            case 2: return "Blue";
            case 3: return "Cyan";
            case 4: return "Magenta";
            case 5: return "Yellow";
            case 6: return "White";
            default: return "Other";
        }
    }

    static final class Mosaic {
        final int width;
        final int height;
        final int repeatRows;
        final int repeatCols;
        final int[] cfaPattern;
        final int[] planeColors;
        final int activeTop;
        final int activeLeft;
        final int activeBottom;
        final int activeRight;
        private final DngLosslessJpegDecoder.Decoded decoded;

        Mosaic(DngLosslessJpegDecoder.Decoded decoded, int width, int height,
                int repeatRows, int repeatCols, int[] cfaPattern, int[] planeColors,
                int activeTop, int activeLeft, int activeBottom, int activeRight) {
            this.decoded = decoded;
            this.width = width;
            this.height = height;
            this.repeatRows = repeatRows;
            this.repeatCols = repeatCols;
            this.cfaPattern = cfaPattern;
            this.planeColors = planeColors;
            this.activeTop = activeTop;
            this.activeLeft = activeLeft;
            this.activeBottom = activeBottom;
            this.activeRight = activeRight;
        }

        int precision() {
            return decoded.precision;
        }

        int sampleAt(int x, int y) {
            if (x < 0 || x >= width || y < 0 || y >= height) {
                throw new IndexOutOfBoundsException("CFA coordinate outside raster.");
            }
            int jpegX = x / decoded.components;
            int scanComponent = x % decoded.components;
            return decoded.unsignedSample(jpegX, y, scanComponent);
        }

        int cfaPlaneIndexAt(int x, int y) {
            if (x < 0 || x >= width || y < 0 || y >= height) {
                throw new IndexOutOfBoundsException("CFA coordinate outside raster.");
            }
            int patternRow = Math.floorMod(y - activeTop, repeatRows);
            int patternCol = Math.floorMod(x - activeLeft, repeatCols);
            return cfaPattern[patternRow * repeatCols + patternCol];
        }

        int cfaColorAt(int x, int y) {
            return planeColors[cfaPlaneIndexAt(x, y)];
        }
    }
}
