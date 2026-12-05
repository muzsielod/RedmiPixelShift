package io.github.muzsielod.redmipixelshift;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import org.junit.Test;

public class DngLosslessJpegDecoderTest {
    @Test
    public void decodesTwoInterleavedComponentsAndPreservesSeparateSamples() throws Exception {
        byte[] jpeg = twoComponentJpeg(1);
        DngLosslessJpegDecoder.Decoded decoded =
                DngLosslessJpegDecoder.decode(jpeg, 0, jpeg.length);
        assertEquals(2, decoded.width);
        assertEquals(1, decoded.height);
        assertEquals(2, decoded.components);
        assertEquals(8, decoded.precision);
        assertEquals(128, decoded.unsignedSample(0, 0, 0));
        assertEquals(128, decoded.unsignedSample(0, 0, 1));
        assertEquals(128, decoded.unsignedSample(1, 0, 0));
        assertEquals(128, decoded.unsignedSample(1, 0, 1));
    }

    @Test
    public void predictsFirstColumnFromSameColumnInPreviousRow() throws Exception {
        int width = 3;
        int height = 3;
        int[] expected = {
                100, 200, 120, 220, 140, 240,
                105, 205, 121, 221, 142, 242,
                110, 210, 122, 222, 144, 244
        };
        byte[] jpeg = encodeTwoComponentJpeg(expected, width, height);
        DngLosslessJpegDecoder.Decoded decoded =
                DngLosslessJpegDecoder.decode(jpeg, 0, jpeg.length);

        assertEquals(width, decoded.width);
        assertEquals(height, decoded.height);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                for (int c = 0; c < 2; c++) {
                    assertEquals("sample x=" + x + " y=" + y + " c=" + c,
                            expected[(y * width + x) * 2 + c],
                            decoded.unsignedSample(x, y, c));
                }
            }
        }
    }

    @Test
    public void categorySixteenConsumesNoMantissaBits() throws Exception {
        int[] expected = {0, 100, 101, 102, 103, 104};
        byte[] jpeg = encodeTwoComponentJpeg(expected, 3, 1);
        DngLosslessJpegDecoder.Decoded decoded =
                DngLosslessJpegDecoder.decode(jpeg, 0, jpeg.length);

        for (int x = 0; x < 3; x++) {
            for (int c = 0; c < 2; c++) {
                assertEquals(expected[x * 2 + c], decoded.unsignedSample(x, 0, c));
            }
        }
    }

    @Test
    public void preservesSosOrderWhenFrameComponentIdsAreReversed() throws Exception {
        byte[] jpeg = encodeTwoComponentJpeg(new int[]{123, 456}, 1, 1);
        int sos = -1;
        for (int i = 0; i < jpeg.length - 1; i++) {
            if ((jpeg[i] & 255) == 0xff && (jpeg[i + 1] & 255) == 0xda) {
                sos = i;
                break;
            }
        }
        if (sos < 0) throw new AssertionError("SOS marker not found");
        // Swap the SOS component IDs while leaving the entropy scan order intact.
        int firstId = jpeg[sos + 5] & 255;
        jpeg[sos + 5] = jpeg[sos + 7];
        jpeg[sos + 7] = (byte) firstId;

        DngLosslessJpegDecoder.Decoded decoded =
                DngLosslessJpegDecoder.decode(jpeg, 0, jpeg.length);
        assertEquals(123, decoded.unsignedSample(0, 0, 0));
        assertEquals(456, decoded.unsignedSample(0, 0, 1));
    }

    @Test
    public void rejectsUnknownScanComponentId() {
        byte[] jpeg = twoComponentJpeg(1);
        // SOS starts after SOI + DHT + SOF3. Change first SOS component ID to 9.
        int sos = 58;
        assertEquals(255, jpeg[sos] & 255);
        assertEquals(0xda, jpeg[sos + 1] & 255);
        jpeg[sos + 5] = 9;
        assertThrows(IOException.class, () -> DngLosslessJpegDecoder.decode(jpeg, 0, jpeg.length));
    }

    private static byte[] twoComponentJpeg(int predictor) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        marker(out, 0xd8);
        // Two one-bit DC Huffman tables, each mapping code 0 to category 0.
        marker(out, 0xc4);
        u16(out, 0x0026);
        for (int id = 0; id < 2; id++) {
            out.write(id);
            out.write(1);
            for (int i = 1; i < 16; i++) out.write(0);
            out.write(0);
        }
        marker(out, 0xc3);
        u16(out, 14);
        out.write(8);
        u16(out, 1);
        u16(out, 2);
        out.write(2);
        out.write(0); out.write(0x11); out.write(0);
        out.write(1); out.write(0x11); out.write(0);
        marker(out, 0xda);
        u16(out, 10);
        out.write(2);
        out.write(0); out.write(0x00);
        out.write(1); out.write(0x10);
        out.write(predictor); out.write(0); out.write(0);
        out.write(0x0f); // Four zero Huffman bits, followed by one-bit padding.
        marker(out, 0xd9);
        return out.toByteArray();
    }

    /**
     * Small standards-conforming 16-bit SOF3 fixture encoder. It uses a
     * complete 17-symbol, fixed-width Huffman table so tests can exercise
     * row boundaries and the special SSSS=16 representation.
     */
    private static byte[] encodeTwoComponentJpeg(int[] samples, int width, int height) {
        if (samples.length != width * height * 2) throw new IllegalArgumentException("sample count");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        marker(out, 0xd8);

        marker(out, 0xc4);
        u16(out, 36); // 2-byte length + 1 table-info + 16 counts + 17 symbols
        out.write(0); // DC table 0
        for (int i = 0; i < 16; i++) out.write(i == 4 ? 17 : 0); // 17 codes of length 5
        for (int i = 0; i <= 16; i++) out.write(i);

        marker(out, 0xc3);
        u16(out, 14);
        out.write(16); // precision
        u16(out, height);
        u16(out, width);
        out.write(2);
        out.write(0); out.write(0x11); out.write(0);
        out.write(1); out.write(0x11); out.write(0);

        marker(out, 0xda);
        u16(out, 10);
        out.write(2);
        out.write(0); out.write(0);
        out.write(1); out.write(0);
        out.write(1); // predictor 1
        out.write(0);
        out.write(0);

        BitWriter bits = new BitWriter(out);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                for (int c = 0; c < 2; c++) {
                    int index = (y * width + x) * 2 + c;
                    int actual = samples[index];
                    int prediction;
                    if (x == 0 && y == 0) prediction = 32768;
                    else if (y == 0) prediction = samples[index - 2];
                    else if (x == 0) prediction = samples[index - width * 2];
                    else prediction = samples[index - 2];

                    int difference = (actual - prediction) & 0xffff;
                    if (difference >= 32768) difference -= 65536;
                    int category = difference == 0 ? 0
                            : difference == -32768 ? 16
                            : 32 - Integer.numberOfLeadingZeros(Math.abs(difference));
                    bits.write(category, 5); // fixed-width Huffman code equals the symbol
                    if (category > 0 && category < 16) {
                        int mantissa = difference >= 0 ? difference : difference - 1;
                        bits.write(mantissa & ((1 << category) - 1), category);
                    }
                }
            }
        }
        bits.finish();
        marker(out, 0xd9);
        return out.toByteArray();
    }

    private static final class BitWriter {
        private final ByteArrayOutputStream out;
        private int value;
        private int count;

        BitWriter(ByteArrayOutputStream out) {
            this.out = out;
        }

        void write(int bits, int length) {
            for (int shift = length - 1; shift >= 0; shift--) {
                value = (value << 1) | ((bits >>> shift) & 1);
                count++;
                if (count == 8) flushByte();
            }
        }

        void finish() {
            while (count != 0) write(1, 1); // JPEG entropy padding uses one-bits
        }

        private void flushByte() {
            out.write(value);
            if (value == 0xff) out.write(0);
            value = 0;
            count = 0;
        }
    }

    private static void marker(ByteArrayOutputStream out, int marker) {
        out.write(0xff);
        out.write(marker);
    }

    private static void u16(ByteArrayOutputStream out, int value) {
        out.write((value >>> 8) & 255);
        out.write(value & 255);
    }
}
