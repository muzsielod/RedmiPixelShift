package io.github.muzsielod.redmipixelshift;

/** Reads only the lossless-JPEG frame and scan headers in a DNG strip. */
final class DngLosslessJpegInspector {
    private DngLosslessJpegInspector() {}

    static String inspect(byte[] data, long offset, long byteCount) {
        if (offset < 0 || byteCount < 4 || offset + byteCount < offset
                || offset + byteCount > data.length) return "invalid strip bounds";
        int start = (int) offset;
        int end = (int) (offset + byteCount);
        if ((data[start] & 255) != 0xff || (data[start + 1] & 255) != 0xd8)
            return "strip does not begin with JPEG SOI (FF D8)";
        int p = start + 2;
        int width = -1, height = -1, precision = -1, components = -1;
        int predictor = -1, pointTransform = -1, huffmanTables = 0;
        boolean sof3 = false, sos = false;
        while (p + 4 <= end) {
            if ((data[p] & 255) != 0xff) { p++; continue; }
            while (p < end && (data[p] & 255) == 0xff) p++;
            if (p >= end) break;
            int marker = data[p++] & 255;
            if (marker == 0xd9) break;
            if (marker == 0xda) {
                if (p + 2 > end) break;
                int length = u16(data, p);
                if (length < 6 || p + length > end) break;
                int scanComponents = data[p + 2] & 255;
                int tail = p + 3 + scanComponents * 2;
                if (tail + 3 < p + length) {
                    predictor = data[tail] & 255;
                    pointTransform = data[tail + 2] & 15;
                }
                sos = true;
                break;
            }
            if (marker == 0xd8 || marker == 0x01 || (marker >= 0xd0 && marker <= 0xd7))
                continue;
            if (p + 2 > end) break;
            int length = u16(data, p);
            if (length < 2 || p + length > end) break;
            int payload = p + 2;
            int payloadLength = length - 2;
            if (marker == 0xc3 && payloadLength >= 6) {
                precision = data[payload] & 255;
                height = u16(data, payload + 1);
                width = u16(data, payload + 3);
                components = data[payload + 5] & 255;
                sof3 = true;
            } else if (marker == 0xc4) {
                huffmanTables++;
            }
            p += length;
        }
        if (!sof3) return "JPEG SOI found, but SOF3 lossless frame header was not found";
        String result = "SOF3 lossless predictive JPEG, precision=" + precision
                + " bit, dimensions=" + width + "x" + height
                + ", components=" + components + ", DHT segments=" + huffmanTables;
        if (sos) result += ", predictor=" + predictor + ", pointTransform=" + pointTransform;
        else result += ", SOS header not found";
        return result;
    }

    private static int u16(byte[] data, int offset) {
        return ((data[offset] & 255) << 8) | (data[offset + 1] & 255);
    }
}
