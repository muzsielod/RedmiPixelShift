package io.github.muzsielod.redmipixelshift;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import org.junit.Test;

public class DngWhiteBalanceTest {
    @Test
    public void mapsNeutralValuesThroughCfaPlaneColorOrder() throws Exception {
        // Plane order is Blue, Red, Green rather than assumed RGB order.
        double[] gains = DngWhiteBalance.gainsForPlaneColors(
                new int[]{2, 0, 1}, new double[]{0.25, 0.5, 1.0});
        assertArrayEquals(new double[]{2.0, 1.0, 4.0}, gains, 1e-12);
    }

    @Test
    public void normalizesWhiteBalanceToGreen() throws Exception {
        double[] gains = DngWhiteBalance.gainsForPlaneColors(
                new int[]{0, 1, 2}, new double[]{0.5, 1.0, 0.25});
        assertEquals(1.0, gains[1], 0.0);
        assertEquals(2.0, gains[0], 1e-12);
        assertEquals(4.0, gains[2], 1e-12);
    }

    @Test
    public void absentNeutralUsesUnityGains() throws Exception {
        assertArrayEquals(new double[]{1.0, 1.0, 1.0},
                DngWhiteBalance.gainsForPlaneColors(new int[]{0, 1, 2}, null), 0.0);
    }

    @Test
    public void rejectsWrongPlaneCountAndInvalidNeutralValues() throws Exception {
        assertThrowsIOException(() -> DngWhiteBalance.gainsForPlaneColors(
                new int[]{0, 1}, new double[]{0.5, 1.0}));
        assertThrowsIOException(() -> DngWhiteBalance.gainsForPlaneColors(
                new int[]{0, 1, 2}, new double[]{0.5, 0.0, 0.25}));
        assertThrowsIOException(() -> DngWhiteBalance.gainsForPlaneColors(
                new int[]{0, 1, 1}, new double[]{0.5, 1.0, 0.25}));
    }

    private static void assertThrowsIOException(ThrowingRunnable action) throws Exception {
        try {
            action.run();
            throw new AssertionError("Expected IOException.");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().length() > 0);
        }
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
