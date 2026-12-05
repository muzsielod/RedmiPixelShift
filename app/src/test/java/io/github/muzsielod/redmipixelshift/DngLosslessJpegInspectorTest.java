package io.github.muzsielod.redmipixelshift;

import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import org.junit.Test;

public class DngLosslessJpegInspectorTest {
    @Test
    public void readsSof3ComponentsAndSosParameters() {
        byte[] jpeg = sampleJpeg(7, 2);
        String report = DngLosslessJpegInspector.inspect(jpeg, 0, jpeg.length);

        assertTrue(report, report.contains("precision=16 bit"));
        assertTrue(report, report.contains("dimensions=4x2"));
        assertTrue(report, report.contains("frame components=2"));
        assertTrue(report, report.contains("Huffman tables=1"));
        assertTrue(report, report.contains("SOS components=2"));
        assertTrue(report, report.contains("predictor=7"));
        assertTrue(report, report.contains("spectralEnd=0"));
        assertTrue(report, report.contains("pointTransform=2"));
    }

    @Test
    public void rejectsInvalidLosslessPredictor() {
        byte[] jpeg = sampleJpeg(0, 0);
        String report = DngLosslessJpegInspector.inspect(jpeg, 0, jpeg.length);
        assertTrue(report, report.contains("invalid SOS header"));
    }

    @Test
    public void rejectsStripOutsideInputBuffer() {
        String report = DngLosslessJpegInspector.inspect(new byte[8], 4, 8);
        assertTrue(report, report.contains("invalid strip bounds"));
    }

    private static byte[] sampleJpeg(int predictor, int pointTransform) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0xff); out.write(0xd8); // SOI

        // One DC Huffman table with one one-bit code.
        out.write(0xff); out.write(0xc4);
        out.write(0x00); out.write(0x14);
        out.write(0x00);
        out.write(1);
        for (int i = 1; i < 16; i++) out.write(0);
        out.write(0);

        // SOF3: 16-bit, 4x2 pixels, two equally sampled components.
        out.write(0xff); out.write(0xc3);
        out.write(0x00); out.write(0x0e);
        out.write(16); out.write(0); out.write(2); out.write(0); out.write(4); out.write(2);
        out.write(1); out.write(0x11); out.write(0);
        out.write(2); out.write(0x11); out.write(0);

        // SOS with two components, predictor, Se=0, and point transform.
        out.write(0xff); out.write(0xda);
        out.write(0x00); out.write(0x0a);
        out.write(2);
        out.write(1); out.write(0);
        out.write(2); out.write(0);
        out.write(predictor); out.write(0); out.write(pointTransform & 0x0f);
        return out.toByteArray();
    }
}
