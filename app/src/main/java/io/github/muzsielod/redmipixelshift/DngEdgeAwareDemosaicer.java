package io.github.muzsielod.redmipixelshift;

import java.io.IOException;

/**
 * Edge-directed Bayer demosaicing that reads, but never changes, the source CFA mosaic.
 *
 * Output values remain in linear camera-sample space. This class does not apply
 * black-level correction, white balance, color matrices, exposure, gamma or clipping.
 */
final class DngEdgeAwareDemosaicer {
    interface RowConsumer {
        void onRow(int y, double[] red, double[] green, double[] blue);
    }

    private DngEdgeAwareDemosaicer() {}

    static void process(DngCfaReconstructor.Mosaic mosaic, RowConsumer consumer)
            throws IOException {
        if (mosaic == null || consumer == null) throw new IOException("Mosaic and row consumer are required.");
        validateBayer(mosaic);
        int width = mosaic.activeRight - mosaic.activeLeft;
        // Reuse row buffers; the consumer must finish with each row before returning.
        double[] red = new double[width];
        double[] green = new double[width];
        double[] blue = new double[width];
        for (int y = mosaic.activeTop; y < mosaic.activeBottom; y++) {
            for (int x = mosaic.activeLeft; x < mosaic.activeRight; x++) {
                int outputX = x - mosaic.activeLeft;
                int color = mosaic.cfaColorAt(x, y);
                double center = sample(mosaic, x, y);
                if (color == 0) {
                    red[outputX] = center;
                    green[outputX] = edgeDirected(mosaic, x, y);
                    blue[outputX] = diagonal(mosaic, x, y);
                } else if (color == 2) {
                    blue[outputX] = center;
                    green[outputX] = edgeDirected(mosaic, x, y);
                    red[outputX] = diagonal(mosaic, x, y);
                } else {
                    green[outputX] = center;
                    red[outputX] = directionalAtGreen(mosaic, x, y, 0);
                    blue[outputX] = directionalAtGreen(mosaic, x, y, 2);
                }
            }
            consumer.onRow(y - mosaic.activeTop, red, green, blue);
        }
    }

    private static void validateBayer(DngCfaReconstructor.Mosaic mosaic) throws IOException {
        if (mosaic.activeRight - mosaic.activeLeft < 3
                || mosaic.activeBottom - mosaic.activeTop < 3) {
            throw new IOException("Active CFA area is too small for 5x5 edge-directed interpolation.");
        }
        if (mosaic.repeatRows != 2 || mosaic.repeatCols != 2 || mosaic.planeColors.length != 3) {
            throw new IOException("Only a 2x2, three-color Bayer CFA is supported by this demosaicer.");
        }
        int red = 0, green = 0, blue = 0;
        int redIndex = -1, blueIndex = -1;
        for (int i = 0; i < mosaic.cfaPattern.length; i++) {
            int color = mosaic.planeColors[mosaic.cfaPattern[i]];
            if (color == 0) { red++; redIndex = i; }
            else if (color == 1) green++;
            else if (color == 2) { blue++; blueIndex = i; }
            else throw new IOException("Unsupported non-RGB CFA color code " + color + ".");
        }
        if (red != 1 || green != 2 || blue != 1
                || (redIndex / 2 == blueIndex / 2)
                || (redIndex % 2 == blueIndex % 2)) {
            throw new IOException("CFA pattern is not a standard Bayer arrangement.");
        }
    }

    private static double edgeDirected(DngCfaReconstructor.Mosaic m, int x, int y) {
        double horizontal = directional(m, x, y, true);
        double vertical = directional(m, x, y, false);
        double gh = gradient(m, x, y, true);
        double gv = gradient(m, x, y, false);
        if (gh < gv) return horizontal;
        if (gv < gh) return vertical;
        return (horizontal + vertical) * 0.5;
    }

    private static double directionalAtGreen(DngCfaReconstructor.Mosaic m,
            int x, int y, int targetColor) {
        boolean horizontal = colorAt(m, x - 1, y) == targetColor
                || colorAt(m, x + 1, y) == targetColor;
        return directional(m, x, y, horizontal);
    }

    private static double directional(DngCfaReconstructor.Mosaic m,
            int x, int y, boolean horizontal) {
        int dx = horizontal ? 1 : 0;
        int dy = horizontal ? 0 : 1;
        double nearA = sample(m, x - dx, y - dy);
        double nearB = sample(m, x + dx, y + dy);
        double farA = sample(m, x - 2 * dx, y - 2 * dy);
        double farB = sample(m, x + 2 * dx, y + 2 * dy);
        double center = sample(m, x, y);
        return (nearA + nearB) * 0.5 + (2.0 * center - farA - farB) * 0.25;
    }

    private static double gradient(DngCfaReconstructor.Mosaic m,
            int x, int y, boolean horizontal) {
        int dx = horizontal ? 1 : 0;
        int dy = horizontal ? 0 : 1;
        double nearA = sample(m, x - dx, y - dy);
        double nearB = sample(m, x + dx, y + dy);
        double farA = sample(m, x - 2 * dx, y - 2 * dy);
        double farB = sample(m, x + 2 * dx, y + 2 * dy);
        double center = sample(m, x, y);
        return Math.abs(nearA - nearB) + Math.abs(2.0 * center - farA - farB);
    }

    private static double diagonal(DngCfaReconstructor.Mosaic m, int x, int y) {
        double northwest = sample(m, x - 1, y - 1);
        double southeast = sample(m, x + 1, y + 1);
        double northeast = sample(m, x + 1, y - 1);
        double southwest = sample(m, x - 1, y + 1);
        double firstGradient = Math.abs(northwest - southeast);
        double secondGradient = Math.abs(northeast - southwest);
        if (firstGradient < secondGradient) return (northwest + southeast) * 0.5;
        if (secondGradient < firstGradient) return (northeast + southwest) * 0.5;
        return (northwest + northeast + southwest + southeast) * 0.25;
    }

    private static int colorAt(DngCfaReconstructor.Mosaic m, int x, int y) {
        int reflectedX = reflect(x, m.activeLeft, m.activeRight);
        int reflectedY = reflect(y, m.activeTop, m.activeBottom);
        return m.cfaColorAt(reflectedX, reflectedY);
    }

    private static double sample(DngCfaReconstructor.Mosaic m, int x, int y) {
        int reflectedX = reflect(x, m.activeLeft, m.activeRight);
        int reflectedY = reflect(y, m.activeTop, m.activeBottom);
        return m.sampleAt(reflectedX, reflectedY);
    }

    private static int reflect(int value, int minimum, int maximumExclusive) {
        int result = value;
        int maximum = maximumExclusive - 1;
        while (result < minimum || result > maximum) {
            if (result < minimum) result = minimum + (minimum - result);
            if (result > maximum) result = maximum - (result - maximum);
        }
        return result;
    }
}
