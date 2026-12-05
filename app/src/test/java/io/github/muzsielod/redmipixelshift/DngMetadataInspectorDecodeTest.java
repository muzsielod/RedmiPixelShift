package io.github.muzsielod.redmipixelshift;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import org.junit.Test;

public class DngMetadataInspectorDecodeTest {
    @Test
    public void acceptsOptionalAndPreviewSkippableOpcodeLists() throws Exception {
        assertEquals(2, DngMetadataInspector.countSkippableOpcodes(opcodeList(1, 2)));
    }

    @Test
    public void rejectsMandatoryUnsupportedOpcode() throws Exception {
        try {
            DngMetadataInspector.countSkippableOpcodes(opcodeList(0));
            throw new AssertionError("Mandatory unsupported opcode must be rejected.");
        } catch (java.io.IOException expected) {
            assertTrue(expected.getMessage().contains("mandatory"));
        }
    }

    @Test
    public void rejectsTruncatedOpcodeList() throws Exception {
        try {
            DngMetadataInspector.countSkippableOpcodes(new byte[]{0, 0, 0, 1, 0});
            throw new AssertionError("Truncated opcode list must be rejected.");
        } catch (java.io.IOException expected) {
            assertTrue(expected.getMessage().contains("Truncated"));
        }
    }

    private static byte[] opcodeList(int... flags) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        u32be(out, flags.length);
        for (int flag : flags) {
            u32be(out, 9);             // GainMap opcode ID
            u32be(out, 0x01030000);    // DNG 1.3.0.0
            u32be(out, flag);
            u32be(out, 0);             // Empty parameter block
        }
        return out.toByteArray();
    }

    @Test
    public void decodesSupportedSingleStripDngAndReportsPerComponentRanges() throws Exception {
        byte[] dng = tinyDng(twoComponentJpeg(), 0);
        String report = DngMetadataInspector.inspect(new ByteArrayInputStream(dng), "synthetic.dng");

        assertTrue(report, report.contains("RAW decode status: SUCCESS"));
        assertTrue(report, report.contains("Decoded SOF3 frame: 2x1, components=2, precision=8 bit"));
        assertTrue(report, report.contains("Decoded samples: 4"));
        assertTrue(report, report.contains("Component 0 statistics: min=128, max=128"));
        assertTrue(report, report.contains("Component 1 statistics: min=128, max=128"));
        assertTrue(report, report.contains("CFA raster reconstruction: NOT SUPPORTED"));
    }

    @Test
    public void reportsInvalidStripWithoutCrashingMetadataInspection() throws Exception {
        byte[] dng = tinyDng(twoComponentJpeg(), 0x7fffffff);
        String report = DngMetadataInspector.inspect(new ByteArrayInputStream(dng), "bad-strip.dng");

        assertTrue(report, report.contains("RAW decode status: FAILED"));
        assertTrue(report, report.contains("Invalid JPEG strip bounds"));
    }

    private static byte[] tinyDng(byte[] jpeg, long stripOffsetOverride) {
        final int ifdOffset = 8;
        final int entryCount = 8;
        final int stripOffset = ifdOffset + 2 + entryCount * 12 + 4;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write('I'); out.write('I'); u16le(out, 42); u32le(out, ifdOffset);
        u16le(out, entryCount);
        entry(out, 256, 4, 1, 2);                  // ImageWidth
        entry(out, 257, 4, 1, 1);                  // ImageLength
        entry(out, 258, 3, 1, 8);                  // BitsPerSample
        entry(out, 259, 3, 1, 7);                  // Compression: lossless JPEG
        entry(out, 262, 3, 1, 32803);              // PhotometricInterpretation: CFA
        entry(out, 273, 4, 1, stripOffsetOverride == 0 ? stripOffset : stripOffsetOverride);
        entry(out, 277, 3, 1, 2);                  // SamplesPerPixel
        entry(out, 279, 4, 1, jpeg.length);        // StripByteCounts
        u32le(out, 0);                             // next IFD
        while (out.size() < stripOffset) out.write(0);
        out.write(jpeg, 0, jpeg.length);
        return out.toByteArray();
    }

    private static void entry(ByteArrayOutputStream out, int tag, int type, int count, long value) {
        u16le(out, tag); u16le(out, type); u32le(out, count);
        if (type == 3 && count == 1) {
            u16le(out, (int) value); u16le(out, 0);
        } else {
            u32le(out, value);
        }
    }

    private static byte[] twoComponentJpeg() {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        marker(o, 0xd8);
        marker(o, 0xc4); u16be(o, 0x0026);
        for (int id = 0; id < 2; id++) {
            o.write(id); o.write(1);
            for (int i = 1; i < 16; i++) o.write(0);
            o.write(0);
        }
        marker(o, 0xc3); u16be(o, 14);
        o.write(8); u16be(o, 1); u16be(o, 2); o.write(2);
        o.write(0); o.write(0x11); o.write(0);
        o.write(1); o.write(0x11); o.write(0);
        marker(o, 0xda); u16be(o, 10); o.write(2);
        o.write(0); o.write(0x00); o.write(1); o.write(0x10);
        o.write(1); o.write(0); o.write(0);
        o.write(0x0f); // Four zero-difference codes, followed by one-bit padding.
        marker(o, 0xd9);
        return o.toByteArray();
    }

    private static void marker(ByteArrayOutputStream out, int marker) {
        out.write(0xff); out.write(marker);
    }
    private static void u32be(ByteArrayOutputStream out, long value) {
        out.write((int) (value >>> 24) & 255); out.write((int) (value >>> 16) & 255);
        out.write((int) (value >>> 8) & 255); out.write((int) value & 255);
    }
    private static void u16be(ByteArrayOutputStream out, int value) {
        out.write((value >>> 8) & 255); out.write(value & 255);
    }
    private static void u16le(ByteArrayOutputStream out, int value) {
        out.write(value & 255); out.write((value >>> 8) & 255);
    }
    private static void u32le(ByteArrayOutputStream out, long value) {
        out.write((int) value & 255); out.write((int) (value >>> 8) & 255);
        out.write((int) (value >>> 16) & 255); out.write((int) (value >>> 24) & 255);
    }
}
