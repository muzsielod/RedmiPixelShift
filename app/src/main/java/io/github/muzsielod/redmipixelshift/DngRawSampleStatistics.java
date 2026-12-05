package io.github.muzsielod.redmipixelshift;

import java.util.Locale;

/** Numerical diagnostics for decoded SOF3 component samples; does not infer CFA placement. */
final class DngRawSampleStatistics {
    private static final int HISTOGRAM_SIZE = 1 << 16;

    private DngRawSampleStatistics() {}

    static void appendComponent(StringBuilder out,
            DngLosslessJpegDecoder.Decoded decoded,
            int component,
            Double blackLevel,
            Double whiteLevel,
            boolean thresholdsComparable) {
        long[] histogram = new long[HISTOGRAM_SIZE];
        long sum = 0;
        long belowBlack = 0;
        long withinRange = 0;
        long aboveWhite = 0;
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        long count = (long) decoded.width * decoded.height;

        for (int y = 0; y < decoded.height; y++) {
            for (int x = 0; x < decoded.width; x++) {
                int value = decoded.unsignedSample(x, y, component);
                histogram[value]++;
                sum += value;
                if (value < min) min = value;
                if (value > max) max = value;

                if (thresholdsComparable) {
                    if (value < blackLevel) belowBlack++;
                    else if (value > whiteLevel) aboveWhite++;
                    else withinRange++;
                }
            }
        }

        double mean = sum / (double) count;
        out.append("Component ").append(component).append(" statistics: min=").append(min)
                .append(", max=").append(max)
                .append(", mean=").append(String.format(Locale.US, "%.2f", mean))
                .append(", nearest-rank percentiles: p0.1=").append(percentile(histogram, count, 0.1))
                .append(", p1=").append(percentile(histogram, count, 1.0))
                .append(", p50=").append(percentile(histogram, count, 50.0))
                .append(", p99=").append(percentile(histogram, count, 99.0))
                .append(", p99.9=").append(percentile(histogram, count, 99.9))
                .append('\n');

        if (thresholdsComparable) {
            out.append("  Black/white distribution [")
                    .append(String.format(Locale.US, "%.3f", blackLevel)).append("..")
                    .append(String.format(Locale.US, "%.3f", whiteLevel)).append("]: below=")
                    .append(belowBlack).append(", within=").append(withinRange)
                    .append(", above=").append(aboveWhite)
                    .append(" (aggregate comparison; samples are not CFA-mapped)\n");
        } else {
            out.append("  Black/white distribution: NOT EVALUATED — black-level/CFA mapping is not uniform or requires linearization.\n");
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
}
