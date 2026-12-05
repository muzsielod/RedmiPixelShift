package io.github.muzsielod.redmipixelshift;

import java.io.IOException;

/**
 * Bounded decoder for a single interleaved SOF3 lossless-JPEG scan.
 *
 * Supports equal 1x1 component sampling, Huffman DC difference tables,
 * predictor selections 1..7, point transforms, byte stuffing and restart
 * intervals. It returns samples interleaved in SOS scan order. DNG CFA raster
 * mapping is handled separately after TIFF geometry and CFA tags are validated.
 */
final class DngLosslessJpegDecoder {
    private static final int MAX_PIXELS = 20_000_000;
    // Bound the short[] output to 32 MiB, keeping full-resolution mobile DNG analysis predictable.
    private static final int MAX_DECODED_SAMPLES = 16_000_000;

    private DngLosslessJpegDecoder() {}

    static Decoded decode(byte[] data, long offset, long byteCount) throws IOException {
        if (data == null || offset < 0 || byteCount < 4 || offset + byteCount < offset
                || offset + byteCount > data.length) {
            throw new IOException("Invalid JPEG strip bounds.");
        }

        int start = (int) offset;
        int end = (int) (offset + byteCount);
        int p = start;
        if (u8(data, p++) != 0xff || u8(data, p++) != 0xd8) {
            throw new IOException("Missing JPEG SOI.");
        }

        Frame frame = null;
        Scan scan = null;
        Huffman[] tables = new Huffman[4];
        int restartInterval = 0;

        while (p < end) {
            if (u8(data, p++) != 0xff) {
                throw new IOException("Invalid JPEG marker alignment.");
            }
            while (p < end && u8(data, p) == 0xff) p++;
            if (p >= end) throw new IOException("Truncated JPEG marker.");

            int marker = u8(data, p++);
            if (marker == 0xd9) break;
            if (marker == 0xda) {
                int len = readU16(data, p, end);
                if (len < 2 || p + len > end) throw new IOException("Invalid SOS length.");
                scan = parseScan(data, p + 2, p + len);
                p += len;
                break;
            }
            if (marker == 0xd8 || marker == 0x01 || (marker >= 0xd0 && marker <= 0xd7)) {
                throw new IOException("Unexpected standalone JPEG marker.");
            }

            int len = readU16(data, p, end);
            if (len < 2 || (long) p + len > end) throw new IOException("Invalid JPEG segment length.");
            int a = p + 2;
            int b = p + len;
            if (marker == 0xc3) frame = parseFrame(data, a, b);
            else if (marker == 0xc4) parseDht(data, a, b, tables);
            else if (marker == 0xdd) {
                if (len != 4) throw new IOException("Invalid DRI.");
                restartInterval = readU16(data, a, end);
            }
            p += len;
        }

        if (frame == null || scan == null) {
            throw new IOException("SOF3 frame or SOS scan missing.");
        }
        if (frame.width <= 0 || frame.height <= 0
                || (long) frame.width * frame.height > MAX_PIXELS) {
            throw new IOException("Unsupported or excessive SOF3 dimensions.");
        }

        for (int i = 0; i < scan.components; i++) {
            int id = scan.frameIndex[i];
            int resolved = -1;
            for (int j = 0; j < frame.components; j++) {
                if (frame.ids[j] == id) resolved = j;
            }
            if (resolved < 0) {
                throw new IOException("SOS references unknown frame component ID " + id + ".");
            }
            for (int j = 0; j < i; j++) {
                if (scan.frameIndex[j] == resolved) {
                    throw new IOException("Duplicate component in SOS scan.");
                }
            }
            scan.frameIndex[i] = resolved;
        }

        if (scan.components != frame.components) {
            throw new IOException("Only a single interleaved scan containing every frame component is supported.");
        }
        if (frame.components < 1 || frame.components > 4) {
            throw new IOException("Unsupported component count.");
        }
        for (int i = 0; i < frame.components; i++) {
            if (frame.h[i] != 1 || frame.v[i] != 1) {
                throw new IOException("Non-1x1 component sampling is not supported.");
            }
            int table = scan.dc[i];
            if (table < 0 || table >= tables.length || tables[table] == null) {
                throw new IOException("Missing DC Huffman table " + table + ".");
            }
        }

        long sampleCount = (long) frame.width * frame.height * frame.components;
        if (sampleCount > MAX_DECODED_SAMPLES) {
            throw new IOException("Decoded sample buffer exceeds the 32 MiB safety limit.");
        }

        short[] output = new short[(int) sampleCount];
        int precision = frame.precision;
        int effective = precision - scan.pointTransform;
        if (effective < 2 || effective > 16) throw new IOException("Invalid point transform.");

        int initial = 1 << (effective - 1);
        int mask = (1 << effective) - 1;
        int rowStride = frame.width * frame.components;
        BitReader bits = new BitReader(data, p, end);

        // A restart interval can begin partway through a raster row. T.81
        // resets the first sample to the midpoint, uses Ra for the remainder
        // of that interval's first line, Rb for the first sample of later
        // lines, and the selected predictor elsewhere.
        int intervalStartX = 0;
        int intervalStartY = 0;
        int restartNumber = 0;
        int mcusInInterval = 0;

        for (int y = 0; y < frame.height; y++) {
            for (int x = 0; x < frame.width; x++) {
                if (restartInterval > 0 && mcusInInterval == restartInterval) {
                    bits.consumeRestart(0xd0 + (restartNumber++ & 7));
                    mcusInInterval = 0;
                    intervalStartX = x;
                    intervalStartY = y;
                }

                for (int s = 0; s < scan.components; s++) {
                    // The decoded interleaved row is in SOS scan order. DNG readers
                    // spool samples in this order; component IDs are used only to
                    // resolve each scan component's frame metadata.
                    int component = s;
                    int category = tables[scan.dc[s]].decode(bits);
                    if (category > effective) {
                        throw new IOException("Difference category exceeds sample precision.");
                    }

                    // T.81 defines SSSS=16 as the single difference -32768;
                    // unlike categories 1..15 it carries no additional bits.
                    int difference;
                    if (category == 0) difference = 0;
                    else if (category == 16) difference = -32768;
                    else difference = receiveExtend(bits, category);

                    int index = (y * frame.width + x) * frame.components + component;
                    int predictor;
                    if (y == intervalStartY) {
                        predictor = x == intervalStartX
                                ? initial
                                : unsigned(output[index - frame.components]);
                    } else if (x == 0) {
                        predictor = unsigned(output[index - rowStride]);
                    } else {
                        int ra = unsigned(output[index - frame.components]);
                        int rb = unsigned(output[index - rowStride]);
                        int rc = unsigned(output[index - rowStride - frame.components]);
                        predictor = predict(scan.predictor, ra, rb, rc);
                    }

                    int reconstructed = (predictor + difference) & mask;
                    // Keep the point-transformed-domain value until the full
                    // scan is complete; predictors operate in this domain.
                    output[index] = (short) reconstructed;
                }
                mcusInInterval++;
            }
        }

        if (scan.pointTransform > 0) {
            for (int i = 0; i < output.length; i++) {
                output[i] = (short) (unsigned(output[i]) << scan.pointTransform);
            }
        }

        return new Decoded(frame.width, frame.height, frame.components,
                precision, scan.pointTransform, output);
    }

    private static int unsigned(short value) {
        return value & 0xffff;
    }

    private static int predict(int selection, int ra, int rb, int rc) throws IOException {
        switch (selection) {
            case 1: return ra;
            case 2: return rb;
            case 3: return rc;
            case 4: return ra + rb - rc;
            case 5: return ra + ((rb - rc) >> 1);
            case 6: return rb + ((ra - rc) >> 1);
            case 7: return (ra + rb) >> 1;
            default: throw new IOException("Invalid lossless predictor.");
        }
    }

    private static int receiveExtend(BitReader bits, int count) throws IOException {
        int value = bits.readBits(count);
        return value < (1 << (count - 1))
                ? value - ((1 << count) - 1)
                : value;
    }

    private static Frame parseFrame(byte[] data, int a, int b) throws IOException {
        if (b - a < 6) throw new IOException("Truncated SOF3.");
        Frame frame = new Frame();
        frame.precision = u8(data, a);
        frame.height = readU16(data, a + 1, b);
        frame.width = readU16(data, a + 3, b);
        frame.components = u8(data, a + 5);
        if (frame.precision < 2 || frame.precision > 16 || frame.components < 1
                || b - a != 6 + 3 * frame.components) {
            throw new IOException("Invalid SOF3 header.");
        }
        frame.ids = new int[frame.components];
        frame.h = new int[frame.components];
        frame.v = new int[frame.components];
        for (int i = 0, q = a + 6; i < frame.components; i++, q += 3) {
            frame.ids[i] = u8(data, q);
            frame.h[i] = u8(data, q + 1) >>> 4;
            frame.v[i] = u8(data, q + 1) & 15;
        }
        return frame;
    }

    private static Scan parseScan(byte[] data, int a, int b) throws IOException {
        if (b - a < 4) throw new IOException("Truncated SOS.");
        Scan scan = new Scan();
        int count = u8(data, a);
        if (count < 1 || b - a != 1 + 2 * count + 3) {
            throw new IOException("Invalid SOS header.");
        }
        scan.components = count;
        scan.frameIndex = new int[count];
        scan.dc = new int[count];
        int q = a + 1;
        for (int i = 0; i < count; i++, q += 2) {
            int id = u8(data, q);
            int selector = u8(data, q + 1);
            scan.dc[i] = selector >>> 4;
            if ((selector & 15) != 0) {
                throw new IOException("Lossless JPEG SOS AC selector must be zero.");
            }
            scan.frameIndex[i] = id;
        }
        scan.predictor = u8(data, q++);
        int spectralEnd = u8(data, q++);
        int approximation = u8(data, q);
        if (spectralEnd != 0 || (approximation >>> 4) != 0
                || scan.predictor < 1 || scan.predictor > 7) {
            throw new IOException("Unsupported lossless scan parameters.");
        }
        scan.pointTransform = approximation & 15;
        return scan;
    }

    private static void parseDht(byte[] data, int a, int b, Huffman[] tables) throws IOException {
        int p = a;
        while (p < b) {
            if (p + 17 > b) throw new IOException("Truncated DHT.");
            int info = u8(data, p++);
            int tableClass = info >>> 4;
            int id = info & 15;
            if (tableClass != 0 || id >= tables.length) {
                throw new IOException("Unsupported Huffman table class or ID.");
            }
            int[] counts = new int[16];
            int total = 0;
            for (int i = 0; i < 16; i++) {
                counts[i] = u8(data, p++);
                total += counts[i];
            }
            if (total < 1 || p + total > b) throw new IOException("Invalid DHT symbol count.");
            int[] values = new int[total];
            for (int i = 0; i < total; i++) values[i] = u8(data, p++);
            tables[id] = new Huffman(counts, values);
        }
    }

    private static int readU16(byte[] data, int p, int end) throws IOException {
        if (p < 0 || p + 2 > end) throw new IOException("Truncated JPEG field.");
        return (u8(data, p) << 8) | u8(data, p + 1);
    }

    private static int u8(byte[] data, int p) throws IOException {
        if (p < 0 || p >= data.length) throw new IOException("JPEG offset outside input.");
        return data[p] & 255;
    }

    static final class Decoded {
        final int width;
        final int height;
        final int components;
        final int precision;
        final int pointTransform;
        final short[] samples;

        Decoded(int width, int height, int components, int precision,
                int pointTransform, short[] samples) {
            this.width = width;
            this.height = height;
            this.components = components;
            this.precision = precision;
            this.pointTransform = pointTransform;
            this.samples = samples;
        }

        int unsignedSample(int x, int y, int component) {
            return samples[(y * width + x) * components + component] & 0xffff;
        }
    }

    private static final class Frame {
        int width, height, precision, components;
        int[] ids, h, v;
    }

    private static final class Scan {
        int components, predictor, pointTransform;
        int[] frameIndex, dc;
    }

    private static final class Huffman {
        final int[] min = new int[17];
        final int[] max = new int[17];
        final int[] valueOffset = new int[17];
        final int[] symbols;

        Huffman(int[] counts, int[] symbols) {
            this.symbols = symbols;
            int code = 0;
            int k = 0;
            for (int length = 1; length <= 16; length++) {
                if (counts[length - 1] > 0) {
                    min[length] = code;
                    max[length] = code + counts[length - 1] - 1;
                    valueOffset[length] = k - code;
                    k += counts[length - 1];
                    code += counts[length - 1];
                } else {
                    min[length] = 1;
                    max[length] = 0;
                }
                code <<= 1;
            }
        }

        int decode(BitReader bits) throws IOException {
            int code = 0;
            for (int length = 1; length <= 16; length++) {
                code = (code << 1) | bits.readBit();
                if (max[length] >= min[length] && code >= min[length] && code <= max[length]) {
                    int index = valueOffset[length] + code;
                    if (index < 0 || index >= symbols.length) {
                        throw new IOException("Invalid Huffman code.");
                    }
                    return symbols[index];
                }
            }
            throw new IOException("Invalid Huffman code.");
        }
    }

    private static final class BitReader {
        final byte[] data;
        final int end;
        int p, buffer, bits;

        BitReader(byte[] data, int p, int end) {
            this.data = data;
            this.p = p;
            this.end = end;
        }

        int readBit() throws IOException {
            if (bits == 0) fill();
            bits--;
            return (buffer >>> bits) & 1;
        }

        int readBits(int count) throws IOException {
            int value = 0;
            for (int i = 0; i < count; i++) value = (value << 1) | readBit();
            return value;
        }

        void fill() throws IOException {
            if (p >= end) throw new IOException("Unexpected end of JPEG entropy data.");
            int value = data[p++] & 255;
            if (value == 255) {
                if (p >= end) throw new IOException("Truncated entropy marker.");
                int next = data[p++] & 255;
                if (next == 0) value = 255;
                else throw new IOException("Unexpected marker in entropy data: FF" + Integer.toHexString(next));
            }
            buffer = value;
            bits = 8;
        }

        void consumeRestart(int expected) throws IOException {
            bits = 0;
            if (p >= end || (data[p++] & 255) != 255) {
                throw new IOException("Missing restart marker.");
            }
            while (p < end && (data[p] & 255) == 255) p++;
            if (p >= end || (data[p++] & 255) != expected) {
                throw new IOException("Unexpected restart marker.");
            }
        }
    }
}
