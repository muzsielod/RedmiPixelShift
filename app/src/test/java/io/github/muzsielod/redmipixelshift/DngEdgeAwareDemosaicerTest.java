package io.github.muzsielod.redmipixelshift;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.fail;

import java.io.IOException;
import org.junit.Test;

public class DngEdgeAwareDemosaicerTest {
    @Test
    public void reconstructsConstantBayerPlanesWithoutChangingCfaSamples() throws Exception {
        DngCfaReconstructor.Mosaic mosaic = constantMosaic(8, 8);
        short[] original = mosaicSamples(mosaic);
        final int[] rows = {0};

        DngEdgeAwareDemosaicer.process(mosaic, (y, red, green, blue) -> {
            rows[0]++;
            assertEquals(y, rows[0] - 1);
            for (int x = 0; x < red.length; x++) {
                assertEquals(100.0, red[x], 0.0001);
                assertEquals(200.0, green[x], 0.0001);
                assertEquals(300.0, blue[x], 0.0001);
            }
        });

        assertEquals(8, rows[0]);
        assertArrayEquals(original, mosaicSamples(mosaic));
    }

    @Test
    public void rejectsNonBayerCfaPattern() throws Exception {
        DngCfaReconstructor.Mosaic mosaic = mosaicWithPattern(
                8, 8, new int[]{0, 1, 1, 2});
        try {
            DngEdgeAwareDemosaicer.process(mosaic, (y, r, g, b) -> fail("Unsupported CFA must not render."));
            fail("Expected unsupported CFA error.");
        } catch (IOException expected) {
            assertEquals("CFA pattern is not a standard Bayer arrangement.", expected.getMessage());
        }
    }

    private static DngCfaReconstructor.Mosaic constantMosaic(int width, int height) {
        return mosaicWithPattern(width, height, new int[]{1, 0, 2, 1});
    }

    private static DngCfaReconstructor.Mosaic mosaicWithPattern(
            int width, int height, int[] pattern) {
        int components = 2;
        int jpegWidth = width / components;
        short[] samples = new short[jpegWidth * height * components];
        int[] planeColors = {0, 1, 2};
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int plane = pattern[(y % 2) * 2 + (x % 2)];
                int value = planeColors[plane] == 0 ? 100
                        : planeColors[plane] == 1 ? 200 : 300;
                int index = (y * jpegWidth + x / components) * components + x % components;
                samples[index] = (short) value;
            }
        }
        DngLosslessJpegDecoder.Decoded decoded = new DngLosslessJpegDecoder.Decoded(
                jpegWidth, height, components, 10, 0, samples);
        return new DngCfaReconstructor.Mosaic(decoded, width, height,
                2, 2, pattern, planeColors, 0, 0, height, width);
    }

    private static short[] mosaicSamples(DngCfaReconstructor.Mosaic mosaic) {
        short[] result = new short[mosaic.width * mosaic.height];
        for (int y = 0; y < mosaic.height; y++) {
            for (int x = 0; x < mosaic.width; x++) {
                result[y * mosaic.width + x] = (short) mosaic.sampleAt(x, y);
            }
        }
        return result;
    }
}
