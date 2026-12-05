package io.github.muzsielod.redmipixelshift;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

public class DngFrameRegistrationTest {
    @Test public void estimatesKnownTwoPixelTranslationOnGreenCfaPhase() throws Exception {
        int width = 256, height = 256;
        DngCfaReconstructor.Mosaic reference = mosaic(width, height, 0);
        DngCfaReconstructor.Mosaic shifted = mosaic(width, height, 2);
        DngFrameRegistration.SequenceResult result =
                DngFrameRegistration.analyze(Arrays.asList(reference, shifted));
        DngFrameRegistration.FrameResult frame = result.frames.get(1);
        assertTrue("correlation should be useful: " + frame.confidence, frame.confidence > 0.8);
        assertTrue("distinct peak should be separated: " + frame.peakMargin, frame.peakMargin > 0.01);
        assertEquals(2.0, frame.offsetX, 0.35);
        assertEquals(0.0, frame.offsetY, 0.35);
        assertTrue(frame.usable);
        assertEquals("3x3 spatial diagnostic grid", 9, frame.regions.size());
        String report = result.report();
        assertTrue("report must include spatial grid heading",
                report.contains("Spatial consistency grid (3x3"));
        assertTrue("report must include region coordinates",
                report.contains("Region [1,1]:"));
        assertTrue("report must include local/global deviation",
                report.contains("deviationFromGlobal="));
        for (DngFrameRegistration.RegionResult region : frame.regions) {
            assertTrue("region offset should be finite",
                    Double.isFinite(region.offsetX) && Double.isFinite(region.offsetY));
        }
    }

    @Test
    public void rejectsPeakAtSearchBoundaryInsteadOfTreatingItAsReliable() throws Exception {
        DngCfaReconstructor.Mosaic reference = mosaic(256, 256, 0);
        DngCfaReconstructor.Mosaic shifted = mosaic(256, 256, 32);
        DngFrameRegistration.SequenceResult result =
                DngFrameRegistration.analyze(Arrays.asList(reference, shifted));
        DngFrameRegistration.FrameResult frame = result.frames.get(1);
        assertFalse(frame.usable);
        assertTrue(frame.note.contains("search boundary"));
    }

    @Test(expected = java.io.IOException.class)
    public void requiresAtLeastTwoFrames() throws Exception {
        DngFrameRegistration.analyze(Collections.singletonList(mosaic(256, 256, 0)));
    }

    private static DngCfaReconstructor.Mosaic mosaic(int width, int height, int shiftX)
            throws Exception {
        int jpegWidth = width / 2;
        short[] samples = new short[jpegWidth * height * 2];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int sourceX = x - shiftX;
                int value = sourceX < 0 ? 300 : texture(sourceX, y);
                samples[(y * jpegWidth + x / 2) * 2 + (x & 1)] = (short) value;
            }
        }
        DngLosslessJpegDecoder.Decoded decoded =
                new DngLosslessJpegDecoder.Decoded(jpegWidth, height, 2, 16, 0, samples);
        return DngCfaReconstructor.reconstruct(decoded, width, height, 16, 1, 32803, 1,
                new long[]{2, 2}, new long[]{1, 0, 2, 1},
                new long[]{0, 1, 2}, new long[]{0, 0, height, width});
    }

    private static int texture(int x, int y) {
        int value = x * 73856093 ^ y * 19349663 ^ (x * y) * 83492791;
        value ^= value >>> 13;
        value *= 1274126177;
        value ^= value >>> 16;
        return 128 + (value & 1023);
    }
}