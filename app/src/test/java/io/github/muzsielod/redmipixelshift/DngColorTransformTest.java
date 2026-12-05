package io.github.muzsielod.redmipixelshift;

import org.junit.Test;

import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class DngColorTransformTest {
    @Test
    public void identityProfilePreservesLinearCameraValues() throws Exception {
        DngColorTransform transform = DngColorTransform.create(identityAnalysis());
        assertEquals(0.96422, transform.cameraToXyzD50[0][0], 1e-9);
        assertEquals(1.0, transform.cameraToXyzD50[1][1], 1e-9);
        assertEquals(0.82521, transform.cameraToXyzD50[2][2], 1e-9);
        double[] rgb = transform.toLinearSrgb(1.0, 1.0, 1.0);
        assertEquals(1.0, rgb[0], 2e-5);
        assertEquals(1.0, rgb[1], 2e-5);
        assertEquals(1.0, rgb[2], 2e-5);
        assertTrue(transform.estimatedWhiteKelvin > 4000);
        assertTrue(transform.estimatedWhiteKelvin < 7000);
    }

    @Test
    public void dualIlluminantInterpolationUsesReciprocalTemperature() {
        double weight = DngColorTransform.interpolationWeight(5000, 6504, 2856);
        double expected = (1_000_000.0 / 5000 - 1_000_000.0 / 6504)
                / (1_000_000.0 / 2856 - 1_000_000.0 / 6504);
        assertEquals(expected, weight, 1e-12);
    }

    @Test
    public void interpolationClampsOutsideCalibrationRange() {
        assertEquals(0.0, DngColorTransform.interpolationWeight(9000, 6504, 2856), 0.0);
        assertEquals(1.0, DngColorTransform.interpolationWeight(2000, 6504, 2856), 0.0);
    }

    @Test
    public void mapsStandardDngIlluminants() throws Exception {
        assertEquals(6504.0, DngColorTransform.illuminantKelvin(21), 0.0);
        assertEquals(2856.0, DngColorTransform.illuminantKelvin(17), 0.0);
    }

    @Test
    public void rejectsUnknownIlluminantRatherThanGuessing() throws Exception {
        try {
            DngColorTransform.illuminantKelvin(254);
            fail("Unknown illuminant must be rejected.");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("Unsupported"));
        }
    }

    @Test
    public void rejectsMissingCalibrationMatrices() throws Exception {
        DngMetadataInspector.Analysis a = new DngMetadataInspector.Analysis(
                "", testMosaic(), 64.0, 1023.0, new double[]{1,1,1},
                new double[]{1,1,1}, null, null, identity(), identity(),
                identity(), identity(), 21, 17, new double[]{0});
        try {
            DngColorTransform.create(a);
            fail("Missing ColorMatrix must be rejected.");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("ColorMatrix"));
        }
    }

    private static DngMetadataInspector.Analysis identityAnalysis() {
        double[] id = identity();
        return new DngMetadataInspector.Analysis(
                "", testMosaic(), 64.0, 1023.0, new double[]{1,1,1},
                new double[]{1,1,1}, id, id, id, id, forwardD50White(), forwardD50White(),
                21, 17, new double[]{0});
    }

    private static DngCfaReconstructor.Mosaic testMosaic() {
        DngLosslessJpegDecoder.Decoded decoded = new DngLosslessJpegDecoder.Decoded(
                1, 2, 2, 16, 0, new short[]{100,100,100,100});
        return new DngCfaReconstructor.Mosaic(decoded, 2, 2, 2, 2,
                new int[]{0,1,1,2}, new int[]{0,1,2}, 0, 0, 2, 2);
    }

    private static double[] forwardD50White() {
        return new double[]{0.96422,0,0, 0,1.0,0, 0,0,0.82521};
    }

    private static double[] identity() {
        return new double[]{1,0,0, 0,1,0, 0,0,1};
    }
}
