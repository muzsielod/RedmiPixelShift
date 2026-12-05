package io.github.muzsielod.redmipixelshift;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import org.junit.Test;

public class DngCfaReconstructorTest {
    @Test
    public void mapsTwoInterleavedSof3ComponentsIntoStoredCfaRows() throws Exception {
        short[] samples = {11, 12, 21, 22, 31, 32, 41, 42};
        DngLosslessJpegDecoder.Decoded decoded =
                new DngLosslessJpegDecoder.Decoded(2, 2, 2, 16, 0, samples);

        DngCfaReconstructor.Mosaic mosaic = DngCfaReconstructor.reconstruct(
                decoded, 4, 2, 16, 1, 32803, 1,
                new long[]{2, 2}, new long[]{1, 0, 2, 1},
                new long[]{0, 1, 2}, new long[]{0, 0, 2, 4});

        assertEquals(11, mosaic.sampleAt(0, 0));
        assertEquals(12, mosaic.sampleAt(1, 0));
        assertEquals(21, mosaic.sampleAt(2, 0));
        assertEquals(22, mosaic.sampleAt(3, 0));
        assertEquals(31, mosaic.sampleAt(0, 1));
        assertEquals(42, mosaic.sampleAt(3, 1));
        assertEquals(1, mosaic.cfaPlaneIndexAt(0, 0));
        assertEquals(0, mosaic.cfaPlaneIndexAt(1, 0));
        assertEquals(2, mosaic.cfaPlaneIndexAt(0, 1));
        assertEquals(1, mosaic.cfaPlaneIndexAt(1, 1));
        assertEquals(1, mosaic.cfaColorAt(0, 0));
        assertEquals(0, mosaic.cfaColorAt(1, 0));
        assertEquals(2, mosaic.cfaColorAt(0, 1));
        assertEquals(1, mosaic.cfaColorAt(1, 1));
    }

    @Test
    public void reportsExpectedCountsForTheFourSiteBayerPattern() throws Exception {
        short[] samples = {11, 12, 21, 22, 31, 32, 41, 42};
        DngLosslessJpegDecoder.Decoded decoded =
                new DngLosslessJpegDecoder.Decoded(2, 2, 2, 16, 0, samples);
        DngCfaReconstructor.Mosaic mosaic = DngCfaReconstructor.reconstruct(
                decoded, 4, 2, 16, 1, 32803, 1,
                new long[]{2, 2}, new long[]{1, 0, 2, 1},
                new long[]{0, 1, 2}, new long[]{0, 0, 2, 4});

        StringBuilder report = new StringBuilder();
        DngCfaReconstructor.appendPlaneStatistics(report, mosaic, null, null, false);
        assertTrue(report.toString(), report.toString().contains("CFA plane 0 (CFAPlaneColor=0, Red) statistics: count=2"));
        assertTrue(report.toString(), report.toString().contains("CFA plane 1 (CFAPlaneColor=1, Green) statistics: count=4"));
        assertTrue(report.toString(), report.toString().contains("CFA plane 2 (CFAPlaneColor=2, Blue) statistics: count=2"));
    }

    @Test
    public void anchorsPatternAtActiveAreaRatherThanRasterOrigin() throws Exception {
        DngLosslessJpegDecoder.Decoded decoded =
                new DngLosslessJpegDecoder.Decoded(4, 3, 1, 16, 0, new short[12]);

        DngCfaReconstructor.Mosaic mosaic = DngCfaReconstructor.reconstruct(
                decoded, 4, 3, 16, 1, 32803, 1,
                new long[]{2, 2}, new long[]{1, 0, 2, 1},
                new long[]{0, 1, 2}, new long[]{1, 1, 3, 3});

        assertEquals(1, mosaic.cfaPlaneIndexAt(1, 1));
        assertEquals(0, mosaic.cfaPlaneIndexAt(2, 1));
        assertEquals(2, mosaic.cfaPlaneIndexAt(1, 2));
        assertEquals(1, mosaic.cfaPlaneIndexAt(2, 2));
    }

    @Test
    public void rejectsGeometryThatOnlyMatchesByTotalSampleCount() {
        DngLosslessJpegDecoder.Decoded decoded =
                new DngLosslessJpegDecoder.Decoded(4, 2, 2, 16, 0, new short[16]);

        assertThrows(IOException.class, () -> DngCfaReconstructor.reconstruct(
                decoded, 4, 4, 16, 1, 32803, 1,
                new long[]{2, 2}, new long[]{1, 0, 2, 1},
                new long[]{0, 1, 2}, new long[]{0, 0, 4, 4}));
    }

    @Test
    public void rejectsCfaPatternReferencesOutsidePlaneColorArray() {
        DngLosslessJpegDecoder.Decoded decoded =
                new DngLosslessJpegDecoder.Decoded(2, 2, 2, 16, 0, new short[8]);

        assertThrows(IOException.class, () -> DngCfaReconstructor.reconstruct(
                decoded, 4, 2, 16, 1, 32803, 1,
                new long[]{2, 2}, new long[]{1, 0, 2, 3},
                new long[]{0, 1, 2}, new long[]{0, 0, 2, 4}));
    }
}
