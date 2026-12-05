package io.github.muzsielod.redmipixelshift;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bounded, read-only TIFF/DNG metadata inspector.
 *
 * This performs bounded, read-only decoding of supported lossless-JPEG DNG strips,
 * reconstructs supported CFA mosaics, and validates color-calibration tag payloads.
 * It does not demosaic, apply a color transform, or modify the source DNG.
 */
final class DngMetadataInspector {
    private static final int MAX_FILE_BYTES = 128 * 1024 * 1024;
    private static final int MAX_IFD_ENTRIES = 4096;
    private static final int MAX_VALUES_TO_PRINT = 32;

    private DngMetadataInspector() {}

    static String inspect(InputStream input, String displayName) throws IOException {
        return analyze(input, displayName).report;
    }

    static Analysis analyze(InputStream input, String displayName) throws IOException {
        byte[] data = readBounded(input);
        Tiff tiff = new Tiff(data);
        String report = tiff.report(displayName, data.length);
        return new Analysis(report, tiff.previewMosaic,
                tiff.previewBlackLevel, tiff.previewWhiteLevel, tiff.previewAsShotNeutral,
                tiff.previewAnalogBalance, tiff.previewColorMatrix1, tiff.previewColorMatrix2,
                tiff.previewCameraCalibration1, tiff.previewCameraCalibration2,
                tiff.previewForwardMatrix1, tiff.previewForwardMatrix2,
                tiff.previewIlluminant1, tiff.previewIlluminant2, tiff.previewBaselineExposure);
    }

    static final class Analysis {
        final String report;
        final DngCfaReconstructor.Mosaic mosaic;
        final Double blackLevel;
        final Double whiteLevel;
        final double[] asShotNeutral;
        final double[] analogBalance;
        final double[] colorMatrix1;
        final double[] colorMatrix2;
        final double[] cameraCalibration1;
        final double[] cameraCalibration2;
        final double[] forwardMatrix1;
        final double[] forwardMatrix2;
        final Integer calibrationIlluminant1;
        final Integer calibrationIlluminant2;
        final double[] baselineExposure;

        Analysis(String report, DngCfaReconstructor.Mosaic mosaic,
                Double blackLevel, Double whiteLevel, double[] asShotNeutral,
                double[] analogBalance, double[] colorMatrix1, double[] colorMatrix2,
                double[] cameraCalibration1, double[] cameraCalibration2,
                double[] forwardMatrix1, double[] forwardMatrix2,
                Integer calibrationIlluminant1, Integer calibrationIlluminant2,
                double[] baselineExposure) {
            this.report = report;
            this.mosaic = mosaic;
            this.blackLevel = blackLevel;
            this.whiteLevel = whiteLevel;
            this.asShotNeutral = copy(asShotNeutral);
            this.analogBalance = copy(analogBalance);
            this.colorMatrix1 = copy(colorMatrix1);
            this.colorMatrix2 = copy(colorMatrix2);
            this.cameraCalibration1 = copy(cameraCalibration1);
            this.cameraCalibration2 = copy(cameraCalibration2);
            this.forwardMatrix1 = copy(forwardMatrix1);
            this.forwardMatrix2 = copy(forwardMatrix2);
            this.calibrationIlluminant1 = calibrationIlluminant1;
            this.calibrationIlluminant2 = calibrationIlluminant2;
            this.baselineExposure = copy(baselineExposure);
        }

        private static double[] copy(double[] values) {
            return values == null ? null : values.clone();
        }
    }

    /**
     * Parses a DNG opcode-list container and returns the number of entries that
     * this diagnostic preview is permitted to skip. The list is always
     * big-endian, independently of the TIFF byte order.
     *
     * Unsupported opcodes may be skipped only when marked Optional or when
     * explicitly marked as skippable for preview-quality processing.
     */
    static int countSkippableOpcodes(byte[] encoded) throws IOException {
        if (encoded == null || encoded.length == 0) return 0;
        if (encoded.length < 4 || encoded.length > 4 * 1024 * 1024) {
            throw new IOException("Invalid DNG opcode-list byte length.");
        }
        long count = readOpcodeU32(encoded, 0);
        if (count > 256) throw new IOException("DNG opcode list exceeds the 256-opcode safety limit.");
        int position = 4;
        for (int i = 0; i < (int) count; i++) {
            if (encoded.length - position < 16) {
                throw new IOException("Truncated DNG opcode header.");
            }
            long opcodeId = readOpcodeU32(encoded, position);
            long flags = readOpcodeU32(encoded, position + 8);
            long parameterBytes = readOpcodeU32(encoded, position + 12);
            position += 16;
            if ((flags & ~3L) != 0) {
                throw new IOException("Opcode " + opcodeId + " uses unsupported reserved flag bits.");
            }
            boolean optional = (flags & 1L) != 0;
            boolean previewMaySkip = (flags & 2L) != 0;
            if (!optional && !previewMaySkip) {
                throw new IOException("Opcode " + opcodeId + " is mandatory and is not implemented.");
            }
            if (parameterBytes > encoded.length - position) {
                throw new IOException("Opcode " + opcodeId + " parameter block exceeds its list.");
            }
            position += (int) parameterBytes;
        }
        if (position != encoded.length) {
            throw new IOException("DNG opcode list contains trailing or unparsed bytes.");
        }
        return (int) count;
    }

    private static long readOpcodeU32(byte[] data, int offset) throws IOException {
        if (offset < 0 || offset + 4 > data.length) {
            throw new IOException("Truncated DNG opcode-list integer.");
        }
        return ((data[offset] & 0xffL) << 24)
                | ((data[offset + 1] & 0xffL) << 16)
                | ((data[offset + 2] & 0xffL) << 8)
                | (data[offset + 3] & 0xffL);
    }

    private static byte[] readBounded(InputStream input) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[32 * 1024];
        int total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > MAX_FILE_BYTES) {
                throw new IOException("DNG exceeds the 128 MiB inspection safety limit.");
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static final class Tiff {
        private final byte[] data;
        private boolean littleEndian;
        private final Map<Integer, Entry> primary = new LinkedHashMap<>();
        private final List<Long> subIfdOffsets = new ArrayList<>();
        private final List<Map<Integer, Entry>> subIfds = new ArrayList<>();
        private long firstIfd;
        private DngCfaReconstructor.Mosaic previewMosaic;
        private Double previewBlackLevel;
        private Double previewWhiteLevel;
        private double[] previewAsShotNeutral;
        private double[] previewAnalogBalance;
        private double[] previewColorMatrix1, previewColorMatrix2;
        private double[] previewCameraCalibration1, previewCameraCalibration2;
        private double[] previewForwardMatrix1, previewForwardMatrix2;
        private Integer previewIlluminant1, previewIlluminant2;
        private double[] previewBaselineExposure;

        Tiff(byte[] data) throws IOException {
            this.data = data;
            if (data.length < 8) throw new IOException("File is too small to be a TIFF/DNG container.");
            if (data[0] == 'I' && data[1] == 'I') littleEndian = true;
            else if (data[0] == 'M' && data[1] == 'M') littleEndian = false;
            else throw new IOException("Invalid TIFF byte-order marker.");
            int magic = u16(2);
            if (magic == 43) throw new IOException("BigTIFF is not supported by this metadata inspector.");
            if (magic != 42) throw new IOException("Invalid TIFF magic number: " + magic);
            firstIfd = u32(4);
            parseIfd(firstIfd, primary, true);
            for (long offset : subIfdOffsets) {
                Map<Integer, Entry> ifd = new LinkedHashMap<>();
                parseIfd(offset, ifd, false);
                subIfds.add(ifd);
            }
        }

        private void parseIfd(long offset, Map<Integer, Entry> target, boolean collectSubIfds) throws IOException {
            require(offset, 2);
            int count = u16((int) offset);
            if (count > MAX_IFD_ENTRIES) throw new IOException("Unreasonable TIFF IFD entry count: " + count);
            long tableEnd = offset + 2L + count * 12L + 4L;
            require(offset, 2L + count * 12L + 4L);
            for (int i = 0; i < count; i++) {
                int p = (int) offset + 2 + i * 12;
                int tag = u16(p);
                int type = u16(p + 2);
                long valueCount = u32(p + 4);
                int unit = typeSize(type);
                if (unit == 0 || valueCount > 1_000_000L) continue;
                long bytes = valueCount * unit;
                long valueOffset = bytes <= 4 ? p + 8L : u32(p + 8);
                if (bytes > Integer.MAX_VALUE || valueOffset < 0 || valueOffset + bytes > data.length) continue;
                Entry entry = new Entry(tag, type, valueCount, valueOffset, (int) bytes);
                target.put(tag, entry);
                if (collectSubIfds && tag == 330) {
                    for (long value : entry.values()) {
                        if (value > 0 && value < data.length) subIfdOffsets.add(value);
                    }
                }
            }
            // Validate that the next-IFD pointer itself is present, even though
            // thumbnail IFDs are not needed for this capture pipeline.
            if (tableEnd > data.length) throw new IOException("Truncated TIFF IFD.");
        }

        String report(String name, int size) {
            StringBuilder out = new StringBuilder();
            out.append("DNG FILE: ").append(name).append('\n');
            out.append("Container: classic TIFF, ").append(littleEndian ? "little-endian" : "big-endian").append('\n');
            out.append("File size: ").append(size).append(" bytes\n");
            out.append("Primary IFD offset: ").append(firstIfd).append('\n');
            appendIfd(out, "PRIMARY IFD", primary);
            out.append("SubIFDs: ").append(subIfdOffsets.isEmpty() ? "none" : subIfdOffsets.toString()).append('\n');
            for (int i = 0; i < subIfds.size(); i++) {
                out.append("\n--- SUBIFD ").append(i + 1).append(" @ ").append(subIfdOffsets.get(i)).append(" ---\n");
                appendIfd(out, "RAW/SUBIFD " + (i + 1), subIfds.get(i));
            }
            out.append("RAW decode scope: supported lossless-JPEG strips are decoded; supported row-interleaved CFA layouts are reconstructed.\n");
            out.append("Demosaicing: NOT performed.\n");
            return out.toString();
        }

        private void appendIfd(StringBuilder out, String section, Map<Integer, Entry> ifd) {
            out.append(section).append('\n');
            append(out, "ImageWidth", 256, ifd);
            append(out, "ImageLength", 257, ifd);
            append(out, "BitsPerSample", 258, ifd);
            append(out, "Compression", 259, ifd);
            append(out, "PhotometricInterpretation", 262, ifd);
            append(out, "Make", 271, ifd);
            append(out, "Model", 272, ifd);
            append(out, "StripOffsets", 273, ifd);
            append(out, "Orientation", 274, ifd);
            append(out, "SamplesPerPixel", 277, ifd);
            append(out, "RowsPerStrip", 278, ifd);
            append(out, "StripByteCounts", 279, ifd);
            append(out, "PlanarConfiguration", 284, ifd);
            append(out, "TileOffsets", 324, ifd);
            append(out, "TileByteCounts", 325, ifd);
            append(out, "CFARepeatPatternDim", 33421, ifd);
            append(out, "CFAPattern", 33422, ifd);
            append(out, "DNGVersion", 50706, ifd);
            append(out, "DNGBackwardVersion", 50707, ifd);
            append(out, "UniqueCameraModel", 50708, ifd);
            append(out, "CFAPlaneColor", 50710, ifd);
            append(out, "CFALayout", 50711, ifd);
            append(out, "LinearizationTable", 50712, ifd);
            append(out, "BlackLevelRepeatDim", 50713, ifd);
            append(out, "BlackLevel", 50714, ifd);
            append(out, "BlackLevelDeltaH", 50715, ifd);
            append(out, "BlackLevelDeltaV", 50716, ifd);
            append(out, "WhiteLevel", 50717, ifd);
            append(out, "AnalogBalance", 50727, ifd);
            append(out, "AsShotNeutral", 50728, ifd);
            append(out, "AsShotWhiteXY", 50729, ifd);
            append(out, "BaselineExposure", 50730, ifd);
            append(out, "ColorMatrix1", 50721, ifd);
            append(out, "ColorMatrix2", 50722, ifd);
            append(out, "CameraCalibration1", 50723, ifd);
            append(out, "CameraCalibration2", 50724, ifd);
            append(out, "ReductionMatrix1", 50725, ifd);
            append(out, "ReductionMatrix2", 50726, ifd);
            append(out, "CalibrationIlluminant1", 50778, ifd);
            append(out, "CalibrationIlluminant2", 50779, ifd);
            append(out, "ForwardMatrix1", 50964, ifd);
            append(out, "ForwardMatrix2", 50965, ifd);
            append(out, "NoiseProfile", 50978, ifd);
            append(out, "DefaultCropOrigin", 50719, ifd);
            append(out, "DefaultCropSize", 50720, ifd);
            append(out, "ActiveArea", 50829, ifd);
            append(out, "OpcodeList1", 51008, ifd);
            append(out, "OpcodeList2", 51009, ifd);
            append(out, "OpcodeList3", 51022, ifd);
            appendOpcodePreviewStatus(out, ifd);
            appendColorMetadataValidation(out, ifd);
            out.append("Pixel data layout: ").append(layoutDescription(ifd)).append('\n');
            if (first(ifd, 259, -1) == 7) {
                decodeLosslessJpegStrip(out, ifd);
            }
        }

        private void decodeLosslessJpegStrip(StringBuilder out, Map<Integer, Entry> ifd) {
            Entry offsetsEntry = ifd.get(273);
            Entry countsEntry = ifd.get(279);
            if (offsetsEntry == null || countsEntry == null) {
                out.append("RAW decode status: NOT ATTEMPTED — strip offsets/counts are missing.\n");
                return;
            }
            if (offsetsEntry.count != 1 || countsEntry.count != 1) {
                out.append("RAW decode status: NOT SUPPORTED — exactly one JPEG strip is required; found ")
                        .append(offsetsEntry.count).append(" offset(s) and ")
                        .append(countsEntry.count).append(" byte-count value(s).\n");
                return;
            }
            long[] offsets = offsetsEntry.values();
            long[] counts = countsEntry.values();
            if (offsets.length != 1 || counts.length != 1 || counts[0] <= 0) {
                out.append("RAW decode status: FAILED — invalid strip offset or byte count.\n");
                return;
            }
            out.append("JPEG stream: ")
                    .append(DngLosslessJpegInspector.inspect(data, offsets[0], counts[0])).append('\n');
            try {
                DngLosslessJpegDecoder.Decoded decoded =
                        DngLosslessJpegDecoder.decode(data, offsets[0], counts[0]);
                long sampleCount = (long) decoded.width * decoded.height * decoded.components;
                out.append("RAW decode status: SUCCESS — lossless JPEG entropy stream decoded.\n");
                out.append("Decoded SOF3 frame: ").append(decoded.width).append('x').append(decoded.height)
                        .append(", components=").append(decoded.components)
                        .append(", precision=").append(decoded.precision).append(" bit")
                        .append(", pointTransform=").append(decoded.pointTransform).append('\n');
                out.append("Decoded samples: ").append(sampleCount)
                        .append(" (interleaved in JPEG SOS scan order).\n");
                Double blackLevel = uniformBlackLevel(ifd);
                Entry whiteLevelEntry = ifd.get(50717);
                long whiteValue = first(ifd, 50717, -1);
                boolean thresholdsComparable = blackLevel != null
                        && whiteLevelEntry != null && whiteLevelEntry.count == 1
                        && first(ifd, 277, 1) == 1 && whiteValue >= 0
                        && !ifd.containsKey(50712)
                        && !ifd.containsKey(50715)
                        && !ifd.containsKey(50716);
                Double whiteLevel = thresholdsComparable ? (double) whiteValue : null;
                if (thresholdsComparable) {
                    out.append("RAW level reference: uniform BlackLevel=")
                            .append(String.format(java.util.Locale.US, "%.3f", blackLevel))
                            .append(", WhiteLevel=")
                            .append(String.format(java.util.Locale.US, "%.3f", whiteLevel))
                            .append("; uniform levels permit the aggregate threshold checks below.\n");
                }
                for (int component = 0; component < decoded.components; component++) {
                    DngRawSampleStatistics.appendComponent(out, decoded, component,
                            blackLevel, whiteLevel, thresholdsComparable);
                }

                try {
                    DngCfaReconstructor.Mosaic mosaic = DngCfaReconstructor.reconstruct(
                            decoded,
                            checkedInt(first(ifd, 256, -1), "ImageWidth"),
                            checkedInt(first(ifd, 257, -1), "ImageLength"),
                            singleInt(ifd, 258, -1, "BitsPerSample"),
                            singleInt(ifd, 277, 1, "SamplesPerPixel"),
                            singleInt(ifd, 262, -1, "PhotometricInterpretation"),
                            singleInt(ifd, 50711, 1, "CFALayout"),
                            values(ifd, 33421), values(ifd, 33422),
                            values(ifd, 50710), values(ifd, 50829));
                    out.append("CFA raster reconstruction: SUCCESS — ")
                            .append(mosaic.width).append('x').append(mosaic.height)
                            .append(" single-sample mosaic; row-interleaved SOF3 mapping ")
                            .append(decoded.width).append('x').append(decoded.height)
                            .append('x').append(decoded.components).append(" -> ")
                            .append(mosaic.width).append('x').append(mosaic.height).append(".\n");
                    out.append("CFA repeat pattern: ").append(mosaic.repeatRows).append('x')
                            .append(mosaic.repeatCols).append(", values=")
                            .append(java.util.Arrays.toString(mosaic.cfaPattern))
                            .append(", CFAPlaneColor=").append(java.util.Arrays.toString(mosaic.planeColors))
                            .append("; origin is ActiveArea top-left (")
                            .append(mosaic.activeTop).append(',').append(mosaic.activeLeft).append(").\n");
                    out.append("CFA active area: top=").append(mosaic.activeTop)
                            .append(", left=").append(mosaic.activeLeft)
                            .append(", bottom=").append(mosaic.activeBottom)
                            .append(", right=").append(mosaic.activeRight)
                            .append(" (bottom/right exclusive).\n");
                    long orientation = first(ifd, 274, 1);
                    if (orientation < 1 || orientation > 8) {
                        out.append("Orientation handling: value ").append(orientation)
                                .append(" is outside TIFF/DNG values 1..8; no transform applied, stored raster coordinates retained.\n");
                    } else {
                        out.append("Orientation handling: tag=").append(orientation)
                                .append("; no transform applied, stored raster coordinates retained.\n");
                    }
                    DngCfaReconstructor.appendPlaneStatistics(out, mosaic,
                            blackLevel, whiteLevel, thresholdsComparable);
                    if (previewMosaic == null) {
                        previewMosaic = mosaic;
                        previewBlackLevel = blackLevel;
                        previewAsShotNeutral = numericValues(ifd, 50728);
                        previewAnalogBalance = numericValues(ifd, 50727);
                        previewColorMatrix1 = rationalValues(ifd, 50721);
                        previewColorMatrix2 = rationalValues(ifd, 50722);
                        previewCameraCalibration1 = rationalValues(ifd, 50723);
                        previewCameraCalibration2 = rationalValues(ifd, 50724);
                        previewForwardMatrix1 = rationalValues(ifd, 50964);
                        previewForwardMatrix2 = rationalValues(ifd, 50965);
                        previewIlluminant1 = integerValue(ifd, 50778);
                        previewIlluminant2 = integerValue(ifd, 50779);
                        previewBaselineExposure = rationalValues(ifd, 50730);
                        int opcodeList1Count = skippableOpcodeCount(ifd, 51008);
                        int opcodeList2Count = skippableOpcodeCount(ifd, 51009);
                        int opcodeList3Count = skippableOpcodeCount(ifd, 51022);
                        boolean noRawStageOpcodes = opcodeList1Count == 0;
                        boolean laterOpcodesCanBeSkipped = opcodeList2Count >= 0 && opcodeList3Count >= 0;
                        boolean previewLevelsSafe = blackLevel != null
                                && whiteLevelEntry != null && whiteLevelEntry.count == 1
                                && (whiteLevelEntry.type == 3 || whiteLevelEntry.type == 4)
                                && whiteValue > blackLevel
                                && !ifd.containsKey(50712)
                                && !ifd.containsKey(50715)
                                && !ifd.containsKey(50716)
                                && noRawStageOpcodes
                                && laterOpcodesCanBeSkipped;
                        previewWhiteLevel = previewLevelsSafe ? (double) whiteValue : null;
                    }
                } catch (IOException e) {
                    out.append("CFA raster reconstruction: NOT SUPPORTED — ")
                            .append(e.getMessage() == null ? "CFA layout validation failed" : e.getMessage())
                            .append(".\n");
                }
            } catch (IOException e) {
                out.append("RAW decode status: FAILED — ")
                        .append(e.getClass().getSimpleName()).append(": ")
                        .append(e.getMessage() == null ? "unknown decoder error" : e.getMessage()).append('\n');
            }
        }

        private int skippableOpcodeCount(Map<Integer, Entry> ifd, int tag) {
            Entry entry = ifd.get(tag);
            if (entry == null) return 0;
            if (entry.type != 7 || entry.byteCount != entry.count) return -1;
            try {
                return countSkippableOpcodes(entry.bytes());
            } catch (IOException ignored) {
                return -1;
            }
        }

        private void appendOpcodePreviewStatus(StringBuilder out, Map<Integer, Entry> ifd) {
            int raw = skippableOpcodeCount(ifd, 51008);
            int linear = skippableOpcodeCount(ifd, 51009);
            int demosaiced = skippableOpcodeCount(ifd, 51022);
            out.append("RGB preview opcode handling: ");
            if (raw != 0 || linear < 0 || demosaiced < 0) {
                out.append("NOT SUPPORTED — raw-stage opcodes must be absent and later-stage opcodes must be optional or preview-skippable.\n");
                return;
            }
            out.append("OpcodeList1=none; skipped ").append(linear)
                    .append(" optional/preview-skippable OpcodeList2 opcode(s) and ")
                    .append(demosaiced).append(" optional/preview-skippable OpcodeList3 opcode(s); ")
                    .append("these lens/geometry corrections are not represented in this diagnostic preview.\n");
        }

        /**
         * Returns a single BlackLevel only when every stored CFA repeat value
         * is equal. Component-to-CFA placement is not known at this stage.
         */
        private Double uniformBlackLevel(Map<Integer, Entry> ifd) {
            Entry entry = ifd.get(50714);
            if (entry == null) return null;
            if (entry.count > MAX_VALUES_TO_PRINT + 1) return null;
            double[] values = entry.rationalValues();
            if (values.length == 0 || values.length != entry.count) return null;
            double first = values[0];
            if (!Double.isFinite(first)) return null;
            for (double value : values) {
                if (!Double.isFinite(value) || Math.abs(value - first) > 0.000001) return null;
            }
            return first;
        }

        private String layoutDescription(Map<Integer, Entry> ifd) {
            long compression = first(ifd, 259, -1);
            long photo = first(ifd, 262, -1);
            boolean hasStrips = ifd.containsKey(273) && ifd.containsKey(279);
            boolean hasTiles = ifd.containsKey(324) && ifd.containsKey(325);
            String compressionName = compression == 1 ? "uncompressed" : "compression=" + compression;
            String photoName = photo == 32803 ? "CFA mosaic" : "photometric=" + photo;
            if (hasStrips) return compressionName + ", " + photoName + ", strip storage";
            if (hasTiles) return compressionName + ", " + photoName + ", tiled storage";
            return compressionName + ", " + photoName + ", strip/tile offsets not found";
        }

        private void append(StringBuilder out, String label, int tag, Map<Integer, Entry> ifd) {
            Entry entry = ifd.get(tag);
            out.append(label).append(": ");
            if (entry == null) {
                out.append("not present in this IFD\n");
                return;
            }
            if (entry.type == 2) {
                out.append(entry.ascii()).append('\n');
                return;
            }
            out.append(entry.formatValues()).append('\n');
        }

        private void appendColorMetadataValidation(StringBuilder out, Map<Integer, Entry> ifd) {
            out.append("DNG color-calibration metadata validation\n");
            validateRationalTag(out, ifd, "ColorMatrix1", 50721, 10, 9, false, true);
            validateRationalTag(out, ifd, "ColorMatrix2", 50722, 10, 9, false, true);
            validateRationalTag(out, ifd, "CameraCalibration1", 50723, 10, 9, false, true);
            validateRationalTag(out, ifd, "CameraCalibration2", 50724, 10, 9, false, true);
            validateRationalTag(out, ifd, "ForwardMatrix1", 50964, 10, 9, false, true);
            validateRationalTag(out, ifd, "ForwardMatrix2", 50965, 10, 9, false, true);
            validateRationalTag(out, ifd, "AnalogBalance", 50727, 5, 3, true, false);
            validateAsShotNeutral(out, ifd);
            validateRationalTag(out, ifd, "AsShotWhiteXY", 50729, 5, 2, true, false);
            validateRationalTag(out, ifd, "BaselineExposure", 50730, 10, 1, false, false);
            validateIlluminantTag(out, ifd, "CalibrationIlluminant1", 50778);
            validateIlluminantTag(out, ifd, "CalibrationIlluminant2", 50779);
            validateNoiseProfile(out, ifd);
            boolean hasMatrix1 = ifd.containsKey(50721);
            boolean hasIlluminant1 = ifd.containsKey(50778);
            boolean hasMatrix2 = ifd.containsKey(50722);
            boolean hasIlluminant2 = ifd.containsKey(50779);
            if (hasMatrix1 != hasIlluminant1) {
                out.append("Calibration pair 1: INCOMPLETE — ColorMatrix1 and CalibrationIlluminant1 must be interpreted together.\n");
            }
            if (hasMatrix2 != hasIlluminant2) {
                out.append("Calibration pair 2: INCOMPLETE — ColorMatrix2 and CalibrationIlluminant2 must be interpreted together.\n");
            }
            out.append("Color rendering: the RGB preview uses the DNG dual-illuminant ForwardMatrix path to XYZ D50 and converts to linear sRGB when all required calibration tags are valid; unsupported or incomplete calibration is rejected.\n");
        }

        private void validateRationalTag(StringBuilder out, Map<Integer, Entry> ifd,
                String name, int tag, int expectedType, int expectedCount,
                boolean positive, boolean matrix) {
            Entry entry = ifd.get(tag);
            if (entry == null) return;
            double[] values = entry.rationalValues();
            String validation = matrix
                    ? DngColorMetadataValidator.validateMatrix3x3(entry.type, entry.count, values)
                    : DngColorMetadataValidator.validateRationalVector(
                            entry.type, entry.count, expectedType, expectedCount, values, positive);
            out.append("  ").append(name).append(": ").append(validation).append('\n');
        }

        private void validateAsShotNeutral(StringBuilder out, Map<Integer, Entry> ifd) {
            Entry entry = ifd.get(50728);
            if (entry == null) return;
            double[] values = entry.numericValues();
            String result;
            if (entry.type != 3 && entry.type != 5) {
                result = "INVALID — expected TIFF SHORT type 3 or RATIONAL type 5";
            } else if (entry.count != 3 || values.length != 3) {
                result = "INVALID — expected exactly three ColorPlanes values";
            } else {
                result = "VALID";
                for (double value : values) {
                    if (!Double.isFinite(value) || value <= 0) {
                        result = "INVALID — values must be finite and positive";
                        break;
                    }
                }
            }
            out.append("  AsShotNeutral: ").append(result).append('\n');
        }

        private double[] numericValues(Map<Integer, Entry> ifd, int tag) {
            Entry entry = ifd.get(tag);
            return entry == null ? null : entry.numericValues();
        }

        private double[] rationalValues(Map<Integer, Entry> ifd, int tag) {
            Entry entry = ifd.get(tag);
            if (entry == null || (entry.type != 5 && entry.type != 10)
                    || entry.count > 16) return null;
            double[] values = entry.rationalValues();
            return values.length == entry.count ? values : null;
        }

        private Integer integerValue(Map<Integer, Entry> ifd, int tag) {
            Entry entry = ifd.get(tag);
            if (entry == null || entry.count != 1
                    || (entry.type != 3 && entry.type != 4)) return null;
            long value = first(ifd, tag, -1);
            return value < 0 || value > Integer.MAX_VALUE ? null : (int) value;
        }

        private void validateIlluminantTag(StringBuilder out, Map<Integer, Entry> ifd,
                String name, int tag) {
            Entry entry = ifd.get(tag);
            if (entry == null) return;
            long value = first(ifd, tag, -1);
            out.append("  ").append(name).append(": ")
                    .append(DngColorMetadataValidator.validateIlluminant(entry.type, entry.count, value))
                    .append('\n');
        }

        private void validateNoiseProfile(StringBuilder out, Map<Integer, Entry> ifd) {
            Entry entry = ifd.get(50978);
            if (entry == null) return;
            double[] values = entry.doubleValues();
            String result = DngColorMetadataValidator.validateNoiseProfile(
                    entry.type, entry.count, values);
            out.append("  NoiseProfile: ").append(result).append('\n');
        }

        private String format(long[] values, long count) {
            StringBuilder s = new StringBuilder("[");
            int shown = Math.min(values.length, MAX_VALUES_TO_PRINT);
            for (int i = 0; i < shown; i++) {
                if (i > 0) s.append(", ");
                s.append(values[i]);
            }
            if (count > shown) s.append(", … (").append(count).append(" values)");
            return s.append(']').toString();
        }

        private long first(Map<Integer, Entry> ifd, int tag, long fallback) {
            Entry e = ifd.get(tag);
            if (e == null || e.count == 0) return fallback;
            long[] values = e.values();
            return values.length == 0 ? fallback : values[0];
        }

        private long[] values(Map<Integer, Entry> ifd, int tag) {
            Entry entry = ifd.get(tag);
            return entry == null ? new long[0] : entry.values();
        }

        private int checkedInt(long value, String tagName) throws IOException {
            if (value < 0 || value > Integer.MAX_VALUE) {
                throw new IOException("Invalid or missing " + tagName + " tag value.");
            }
            return (int) value;
        }

        private int singleInt(Map<Integer, Entry> ifd, int tag, int fallback,
                String tagName) throws IOException {
            Entry entry = ifd.get(tag);
            if (entry == null) return fallback;
            if (entry.count != 1) {
                throw new IOException(tagName + " must contain exactly one value.");
            }
            return checkedInt(first(ifd, tag, -1), tagName);
        }

        private int typeSize(int type) {
            switch (type) {
                case 1: case 2: case 6: case 7: return 1;
                case 3: case 8: return 2;
                case 4: case 9: case 11: return 4;
                case 5: case 10: case 12: case 16: case 17: case 18: return 8;
                default: return 0;
            }
        }

        private int u16(int p) throws IOException {
            require(p, 2);
            int a = data[p] & 0xff, b = data[p + 1] & 0xff;
            return littleEndian ? a | (b << 8) : (a << 8) | b;
        }

        private long u32(int p) throws IOException {
            require(p, 4);
            long a = data[p] & 0xffL, b = data[p + 1] & 0xffL;
            long c = data[p + 2] & 0xffL, d = data[p + 3] & 0xffL;
            return littleEndian ? a | (b << 8) | (c << 16) | (d << 24)
                    : (a << 24) | (b << 16) | (c << 8) | d;
        }

        private void require(long offset, long length) throws IOException {
            if (offset < 0 || length < 0 || offset + length < offset || offset + length > data.length) {
                throw new IOException("TIFF structure points outside the file.");
            }
        }

        private final class Entry {
            final int tag, type;
            final long count, offset;
            final int byteCount;
            Entry(int tag, int type, long count, long offset, int byteCount) {
                this.tag = tag; this.type = type; this.count = count;
                this.offset = offset; this.byteCount = byteCount;
            }
            byte[] bytes() {
                return java.util.Arrays.copyOfRange(data, (int) offset, (int) offset + byteCount);
            }
            long[] values() {
                int unit = typeSize(type);
                int n = (int) Math.min(count, MAX_VALUES_TO_PRINT + 1);
                long[] values = new long[n];
                for (int i = 0; i < n; i++) {
                    int p = (int) offset + i * unit;
                    try {
                        if (unit == 1) values[i] = data[p] & 0xffL;
                        else if (unit == 2) values[i] = u16(p);
                        else if (unit == 4) values[i] = u32(p);
                        else values[i] = -1; // Rational/64-bit values are retained as present, not misinterpreted.
                    } catch (IOException ignored) { values[i] = -1; }
                }
                return values;
            }
            double[] numericValues() {
                if (type == 3) {
                    int n = (int) Math.min(count, MAX_VALUES_TO_PRINT + 1);
                    double[] values = new double[n];
                    for (int i = 0; i < n; i++) {
                        try { values[i] = u16((int) offset + i * 2); }
                        catch (IOException e) { values[i] = Double.NaN; }
                    }
                    return values;
                }
                if (type == 5) return rationalValues();
                return new double[0];
            }
            double[] rationalValues() {
                if (type != 5 && type != 10) return new double[0];
                int n = (int) Math.min(count, MAX_VALUES_TO_PRINT + 1);
                double[] values = new double[n];
                for (int i = 0; i < n; i++) {
                    int p = (int) offset + i * 8;
                    try {
                        long numerator = u32(p);
                        long denominator = u32(p + 4);
                        if (type == 10) {
                            numerator = (int) numerator;
                            denominator = (int) denominator;
                        }
                        values[i] = denominator == 0 ? Double.NaN
                                : numerator / (double) denominator;
                    } catch (IOException e) {
                        values[i] = Double.NaN;
                    }
                }
                return values;
            }
            double[] doubleValues() {
                if (type != 12) return new double[0];
                int n = (int) Math.min(count, 4096);
                double[] values = new double[n];
                for (int i = 0; i < n; i++) {
                    int p = (int) offset + i * 8;
                    try {
                        long first = u32(p);
                        long second = u32(p + 4);
                        long bits = littleEndian ? (first | (second << 32)) : ((first << 32) | second);
                        values[i] = Double.longBitsToDouble(bits);
                    } catch (IOException e) {
                        values[i] = Double.NaN;
                    }
                }
                return values;
            }
            String formatValues() {
                if (type == 12) {
                    double[] values = doubleValues();
                    StringBuilder result = new StringBuilder("[");
                    for (int i = 0; i < values.length; i++) {
                        if (i > 0) result.append(", ");
                        result.append(String.format(java.util.Locale.US, "%.8g", values[i]));
                    }
                    if (count > values.length) result.append(", … (").append(count).append(" values)");
                    return result.append(']').toString();
                }
                if (type == 5 || type == 10) {
                    int n = (int) Math.min(count, MAX_VALUES_TO_PRINT);
                    StringBuilder result = new StringBuilder("[");
                    for (int i = 0; i < n; i++) {
                        if (i > 0) result.append(", ");
                        int p = (int) offset + i * 8;
                        try {
                            long numerator = u32(p);
                            long denominator = u32(p + 4);
                            if (type == 10) {
                                numerator = (int) numerator;
                                denominator = (int) denominator;
                            }
                            result.append(numerator).append('/').append(denominator);
                            if (denominator != 0) result.append(" (")
                                    .append(String.format(java.util.Locale.US, "%.6f", numerator / (double) denominator)).append(')');
                        } catch (IOException e) {
                            result.append("invalid");
                        }
                    }
                    if (count > n) result.append(", … (").append(count).append(" values)");
                    return result.append(']').toString();
                }
                return format(values(), count);
            }
            String ascii() {
                int n = Math.min(byteCount, 256);
                return new String(data, (int) offset, n, StandardCharsets.US_ASCII).replace("\u0000", "").trim();
            }
        }
    }
}
