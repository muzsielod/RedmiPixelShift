package io.github.muzsielod.redmipixelshift;

import java.util.ArrayList;
import java.util.List;

/** Strictly inspects JPEG marker segments through SOS; it does not decode pixels. */
final class DngLosslessJpegInspector {
    private DngLosslessJpegInspector() {}

    static String inspect(byte[] data, long offset, long byteCount) {
        if (data == null || offset < 0 || byteCount < 4 || offset + byteCount < offset
                || offset + byteCount > data.length) return "invalid strip bounds";
        int start = (int) offset, end = (int) (offset + byteCount);
        if (u8(data, start) != 0xff || u8(data, start + 1) != 0xd8)
            return "strip does not begin with JPEG SOI (FF D8)";

        Frame frame = null;
        Scan scan = null;
        int p = start + 2, dhtSegments = 0, dhtTables = 0;
        while (p < end) {
            if (u8(data, p) != 0xff) return "invalid JPEG marker alignment at strip offset " + (p - start);
            while (p < end && u8(data, p) == 0xff) p++;
            if (p >= end) return "truncated JPEG marker";
            int marker = u8(data, p++);
            if (marker == 0xda) {
                Segment s = segment(data, p, end);
                if (s == null) return "truncated SOS segment";
                scan = parseScan(data, s.payload, s.payloadEnd);
                if (scan == null) return "invalid SOS header";
                break;
            }
            if (marker == 0xd9) return "JPEG ended before SOS";
            if (marker == 0xd8 || marker == 0x01 || (marker >= 0xd0 && marker <= 0xd7))
                return "unexpected standalone marker FF" + hex(marker);

            Segment s = segment(data, p, end);
            if (s == null) return "invalid/truncated JPEG segment FF" + hex(marker);
            if (marker == 0xc3) {
                frame = parseFrame(data, s.payload, s.payloadEnd);
                if (frame == null) return "invalid SOF3 frame header";
            } else if (marker == 0xc4) {
                int count = countHuffmanTables(data, s.payload, s.payloadEnd);
                if (count < 0) return "invalid DHT segment";
                dhtSegments++;
                dhtTables += count;
            }
            p = s.next;
        }
        if (frame == null) return "JPEG SOI found, but SOF3 lossless frame header was not found";
        if (scan == null) return "SOF3 found, but SOS scan header was not found";

        return "SOF3 lossless predictive JPEG, precision=" + frame.precision
                + " bit, dimensions=" + frame.width + "x" + frame.height
                + ", frame components=" + frame.components.size() + " [" + join(frame.components) + "]"
                + ", DHT segments=" + dhtSegments + ", Huffman tables=" + dhtTables
                + ", SOS components=" + scan.components.size() + " [" + joinScan(scan.components) + "]"
                + ", predictor=" + scan.predictor + ", spectralEnd=" + scan.spectralEnd
                + ", pointTransform=" + scan.pointTransform;
    }

    private static Segment segment(byte[] data, int lengthOffset, int end) {
        if (lengthOffset < 0 || lengthOffset + 2 > end) return null;
        int length = u16(data, lengthOffset);
        if (length < 2 || (long) lengthOffset + length > end) return null;
        int payload = lengthOffset + 2;
        return new Segment(payload, lengthOffset + length, lengthOffset + length);
    }

    private static Frame parseFrame(byte[] data, int start, int end) {
        if (end - start < 6) return null;
        Frame f = new Frame();
        f.precision = u8(data, start);
        f.height = u16(data, start + 1);
        f.width = u16(data, start + 3);
        int n = u8(data, start + 5);
        if (f.precision < 2 || f.precision > 16 || f.width <= 0 || f.height <= 0
                || n <= 0 || end - start != 6 + n * 3) return null;
        int p = start + 6;
        for (int i = 0; i < n; i++, p += 3) {
            int sampling = u8(data, p + 1), h = sampling >>> 4, v = sampling & 15;
            if (h == 0 || v == 0) return null;
            f.components.add(new Component(u8(data, p), h, v, u8(data, p + 2)));
        }
        return f;
    }

    private static Scan parseScan(byte[] data, int start, int end) {
        if (end - start < 4) return null;
        int n = u8(data, start);
        if (n <= 0 || end - start != 1 + n * 2 + 3) return null;
        Scan s = new Scan();
        int p = start + 1;
        for (int i = 0; i < n; i++, p += 2) {
            int selectors = u8(data, p + 1);
            s.components.add(new ScanComponent(u8(data, p), selectors >>> 4, selectors & 15));
        }
        s.predictor = u8(data, p++);
        s.spectralEnd = u8(data, p++);
        int approx = u8(data, p);
        s.pointTransform = approx & 15;
        s.successiveApproximationHigh = approx >>> 4;
        if (s.predictor < 1 || s.predictor > 7 || s.spectralEnd != 0
                || s.successiveApproximationHigh != 0) return null;
        return s;
    }

    private static int countHuffmanTables(byte[] data, int start, int end) {
        int p = start, tables = 0;
        while (p < end) {
            if (p + 17 > end) return -1;
            p++; // table class/id
            int symbols = 0;
            for (int i = 0; i < 16; i++) symbols += u8(data, p++);
            if (symbols <= 0 || p + symbols > end) return -1;
            p += symbols;
            tables++;
        }
        return p == end ? tables : -1;
    }

    private static String join(List<Component> list) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) b.append("; ");
            Component c = list.get(i);
            b.append("id=").append(c.id).append(", sampling=").append(c.h).append('x').append(c.v)
                    .append(", table=").append(c.table);
        }
        return b.toString();
    }

    private static String joinScan(List<ScanComponent> list) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) b.append("; ");
            ScanComponent c = list.get(i);
            b.append("id=").append(c.id).append(", DC-table=").append(c.dc).append(", AC-table=").append(c.ac);
        }
        return b.toString();
    }

    private static int u8(byte[] d, int p) { return d[p] & 255; }
    private static int u16(byte[] d, int p) { return (u8(d, p) << 8) | u8(d, p + 1); }
    private static String hex(int v) {
        final char[] h = "0123456789ABCDEF".toCharArray();
        return new String(new char[]{h[(v >>> 4) & 15], h[v & 15]});
    }

    private static final class Segment {
        final int payload, payloadEnd, next;
        Segment(int payload, int payloadEnd, int next) { this.payload = payload; this.payloadEnd = payloadEnd; this.next = next; }
    }
    private static final class Component {
        final int id, h, v, table;
        Component(int id, int h, int v, int table) { this.id = id; this.h = h; this.v = v; this.table = table; }
    }
    private static final class ScanComponent {
        final int id, dc, ac;
        ScanComponent(int id, int dc, int ac) { this.id = id; this.dc = dc; this.ac = ac; }
    }
    private static final class Frame {
        int precision, width, height;
        final List<Component> components = new ArrayList<>();
    }
    private static final class Scan {
        int predictor, spectralEnd, pointTransform, successiveApproximationHigh;
        final List<ScanComponent> components = new ArrayList<>();
    }
}
