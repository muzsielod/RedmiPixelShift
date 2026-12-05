package io.github.muzsielod.redmipixelshift;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import org.junit.Test;

public class DngLosslessJpegDecoderTest {
    @Test public void decodesTwoInterleavedComponentsAndPreservesSeparateSamples() throws Exception {
        byte[] jpeg=twoComponentJpeg(1);
        DngLosslessJpegDecoder.Decoded decoded=DngLosslessJpegDecoder.decode(jpeg,0,jpeg.length);
        assertEquals(2,decoded.width);
        assertEquals(1,decoded.height);
        assertEquals(2,decoded.components);
        assertEquals(8,decoded.precision);
        assertEquals(128,decoded.unsignedSample(0,0,0));
        assertEquals(128,decoded.unsignedSample(0,0,1));
        assertEquals(128,decoded.unsignedSample(1,0,0));
        assertEquals(128,decoded.unsignedSample(1,0,1));
    }

    @Test public void rejectsUnknownScanComponentId() {
        byte[] jpeg=twoComponentJpeg(1);
        // SOS starts after SOI + DHT + SOF3. Change first SOS component ID to 9.
        int sos=58; // Fixed by the synthetic fixture's exact segment lengths.
        assertEquals(255,jpeg[sos]&255);
        assertEquals(0xda,jpeg[sos+1]&255);
        jpeg[sos+5]=9;
        assertThrows(IOException.class,()->DngLosslessJpegDecoder.decode(jpeg,0,jpeg.length));
    }

    private static byte[] twoComponentJpeg(int predictor) {
        ByteArrayOutputStream o=new ByteArrayOutputStream();
        marker(o,0xd8);
        // Two one-bit DC Huffman tables, each mapping code 0 to category 0.
        marker(o,0xc4); u16(o,0x0026);
        for(int id=0;id<2;id++) {
            o.write(id); o.write(1); for(int i=1;i<16;i++)o.write(0); o.write(0);
        }
        marker(o,0xc3); u16(o,14); o.write(8); u16(o,1); u16(o,2); o.write(2);
        o.write(0);o.write(0x11);o.write(0);
        o.write(1);o.write(0x11);o.write(0);
        marker(o,0xda); u16(o,10); o.write(2);
        o.write(0);o.write(0x00); o.write(1);o.write(0x10);
        o.write(predictor);o.write(0);o.write(0);
        o.write(0x0f); // four zero Huffman bits, then padding ones
        marker(o,0xd9);
        return o.toByteArray();
    }
    private static int find(byte[] b,int a,int v){for(int i=0;i<b.length-1;i++)if((b[i]&255)==a&&(b[i+1]&255)==v)return i;return -1;}
    private static void marker(ByteArrayOutputStream o,int m){o.write(0xff);o.write(m);}
    private static void u16(ByteArrayOutputStream o,int v){o.write((v>>>8)&255);o.write(v&255);}
}