package io.github.muzsielod.redmipixelshift;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Diagnostic-only translation registration for a sequence of CFA mosaics.
 *
 * It correlates one consistent green CFA phase, avoiding comparisons between
 * different Bayer colour sites. It does not resample or modify source mosaics.
 * Estimates are deliberately conservative and are not yet suitable for fusion.
 */
final class DngFrameRegistration {
    private static final int SAMPLE_STEP = 2;
    private static final int SEARCH_RADIUS_SAMPLES = 16; // 32 sensor pixels
    private static final int MIN_GRID_WIDTH = 32;
    private static final int MIN_GRID_HEIGHT = 32;
    private static final double MIN_CONFIDENCE = 0.20;

    private DngFrameRegistration() {}

    static SequenceResult analyze(List<DngCfaReconstructor.Mosaic> frames) throws IOException {
        if (frames == null || frames.size() < 2) {
            throw new IOException("Registration requires at least two decoded CFA frames.");
        }
        DngCfaReconstructor.Mosaic reference = frames.get(0);
        Plane ref = extractGreenPhase(reference);
        List<FrameResult> results = new ArrayList<>();
        results.add(new FrameResult(0, 0.0, 0.0, 1.0, 0.0, true,
                "Reference frame; no offset estimated."));
        for (int i = 1; i < frames.size(); i++) {
            DngCfaReconstructor.Mosaic candidate = frames.get(i);
            validateCompatible(reference, candidate, i);
            Plane moving = extractGreenPhase(candidate);
            if (ref.width != moving.width || ref.height != moving.height) {
                throw new IOException("Frame " + (i + 1) + " has incompatible active-area sampling geometry.");
            }
            Estimate estimate = correlate(ref, moving, ref.width / 2, ref.height / 2, 128);
            List<RegionResult> regions = analyzeRegions(ref, moving, estimate);
            boolean usable = estimate.withinSearchRange && estimate.confidence >= MIN_CONFIDENCE;
            String note = !estimate.withinSearchRange
                    ? "Best match reached the search boundary; increase search range or inspect manually."
                    : usable ? "Translation candidate; spatial agreement is diagnostic-only."
                    : "Low correlation confidence; do not use for fusion.";
            results.add(new FrameResult(i, estimate.dx * SAMPLE_STEP,
                    estimate.dy * SAMPLE_STEP, estimate.confidence, estimate.peakMargin,
                    usable, note, regions));
        }
        return new SequenceResult(ref.width, ref.height, results);
    }

    private static void validateCompatible(DngCfaReconstructor.Mosaic a,
            DngCfaReconstructor.Mosaic b, int index) throws IOException {
        if (a.width != b.width || a.height != b.height
                || a.activeLeft != b.activeLeft || a.activeTop != b.activeTop
                || a.activeRight != b.activeRight || a.activeBottom != b.activeBottom
                || a.repeatRows != b.repeatRows || a.repeatCols != b.repeatCols
                || a.cfaPattern.length != b.cfaPattern.length
                || a.planeColors.length != b.planeColors.length) {
            throw new IOException("Frame " + (index + 1) + " has incompatible CFA geometry or ActiveArea.");
        }
        for (int i = 0; i < a.cfaPattern.length; i++) {
            if (a.cfaPattern[i] != b.cfaPattern[i]) {
                throw new IOException("Frame " + (index + 1) + " has a different CFA pattern.");
            }
        }
        for (int i = 0; i < a.planeColors.length; i++) {
            if (a.planeColors[i] != b.planeColors[i]) {
                throw new IOException("Frame " + (index + 1) + " has different CFA plane colours.");
            }
        }
    }

    private static Plane extractGreenPhase(DngCfaReconstructor.Mosaic mosaic) throws IOException {
        int phaseX = -1;
        int phaseY = -1;
        for (int y = mosaic.activeTop; y < Math.min(mosaic.activeBottom, mosaic.activeTop + mosaic.repeatRows); y++) {
            for (int x = mosaic.activeLeft; x < Math.min(mosaic.activeRight, mosaic.activeLeft + mosaic.repeatCols); x++) {
                if (mosaic.cfaColorAt(x, y) == 1) {
                    phaseX = x;
                    phaseY = y;
                    break;
                }
            }
            if (phaseX >= 0) break;
        }
        if (phaseX < 0) throw new IOException("CFA pattern contains no green plane; registration is unsupported.");
        int width = (mosaic.activeRight - 1 - phaseX) / SAMPLE_STEP + 1;
        int height = (mosaic.activeBottom - 1 - phaseY) / SAMPLE_STEP + 1;
        if (width < MIN_GRID_WIDTH || height < MIN_GRID_HEIGHT) {
            throw new IOException("ActiveArea is too small for reliable registration.");
        }
        double[] values = new double[width * height];
        int p = 0;
        for (int gy = 0; gy < height; gy++) {
            int y = phaseY + gy * SAMPLE_STEP;
            for (int gx = 0; gx < width; gx++) {
                int x = phaseX + gx * SAMPLE_STEP;
                values[p++] = mosaic.sampleAt(x, y);
            }
        }
        return new Plane(width, height, values);
    }

    private static List<RegionResult> analyzeRegions(Plane reference, Plane moving,
            Estimate global) {
        List<RegionResult> regions = new ArrayList<>();
        int[] centerXs = {reference.width / 4, reference.width / 2, reference.width * 3 / 4};
        int[] centerYs = {reference.height / 4, reference.height / 2, reference.height * 3 / 4};
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 3; col++) {
                try {
                    Estimate local = correlate(reference, moving, centerXs[col], centerYs[row], 64);
                    double deviation = Math.hypot(local.dx - global.dx, local.dy - global.dy)
                            * SAMPLE_STEP;
                    regions.add(new RegionResult(row, col, local.dx * SAMPLE_STEP,
                            local.dy * SAMPLE_STEP, local.confidence, local.peakMargin,
                            local.withinSearchRange, deviation));
                } catch (IOException e) {
                    regions.add(new RegionResult(row, col, Double.NaN, Double.NaN,
                            -1.0, 0.0, false, Double.NaN));
                }
            }
        }
        return regions;
    }

    private static Estimate correlate(Plane reference, Plane moving, int centerX,
            int centerY, int halfPatch) throws IOException {
        int radius = Math.min(SEARCH_RADIUS_SAMPLES,
                Math.min(reference.width, reference.height) / 4);
        double[][] scores = new double[radius * 2 + 1][radius * 2 + 1];
        int bestX = 0, bestY = 0;
        double best = -Double.MAX_VALUE;
        for (int dy = -radius; dy <= radius; dy++) {
            for (int dx = -radius; dx <= radius; dx++) {
                double score = normalizedCorrelation(reference, moving, dx, dy, radius,
                        centerX, centerY, halfPatch);
                scores[dy + radius][dx + radius] = score;
                if (score > best) { best = score; bestX = dx; bestY = dy; }
            }
        }
        if (!Double.isFinite(best)) throw new IOException("Could not calculate a finite registration correlation.");
        boolean withinSearchRange = Math.abs(bestX) < radius && Math.abs(bestY) < radius;
        // Ignore the immediate 3x3 neighbourhood around the winning peak. Adjacent
        // samples belong to the same broad correlation peak; the next-best value
        // outside it indicates whether another, distinct alignment is competitive.
        double secondBest = -Double.MAX_VALUE;
        for (int sy = 0; sy < scores.length; sy++) {
            for (int sx = 0; sx < scores[sy].length; sx++) {
                if (Math.abs(sx - (bestX + radius)) <= 1
                        && Math.abs(sy - (bestY + radius)) <= 1) continue;
                secondBest = Math.max(secondBest, scores[sy][sx]);
            }
        }
        double peakMargin = best - secondBest;
        double subX = Math.abs(bestX) < radius
                ? parabolic(scores[bestY + radius][bestX + radius - 1],
                        best, scores[bestY + radius][bestX + radius + 1]) : 0.0;
        double subY = Math.abs(bestY) < radius
                ? parabolic(scores[bestY + radius - 1][bestX + radius],
                        best, scores[bestY + radius + 1][bestX + radius]) : 0.0;
        return new Estimate(bestX + subX, bestY + subY, best, peakMargin, withinSearchRange);
    }

    private static double normalizedCorrelation(Plane a, Plane b, int dx, int dy,
            int margin, int centerX, int centerY, int halfPatch) {
        int left = Math.max(Math.max(margin + 1, -dx + 1), centerX - halfPatch);
        int top = Math.max(Math.max(margin + 1, -dy + 1), centerY - halfPatch);
        int right = Math.min(Math.min(a.width - margin - 1, b.width - dx - margin - 1), centerX + halfPatch);
        int bottom = Math.min(Math.min(a.height - margin - 1, b.height - dy - margin - 1), centerY + halfPatch);
        long count = 0;
        double sumA = 0, sumB = 0, sumAA = 0, sumBB = 0, sumAB = 0;
        int stride = 2;
        for (int y = top; y < bottom; y += stride) {
            int ay = y * a.width;
            int by = (y + dy) * b.width;
            for (int x = left; x < right; x += stride) {
                double av = a.values[ay + x];
                double bv = b.values[by + x + dx];
                sumA += av; sumB += bv;
                sumAA += av * av; sumBB += bv * bv; sumAB += av * bv;
                count++;
            }
        }
        if (count < 64) return -1;
        double cov = sumAB - sumA * sumB / count;
        double varA = sumAA - sumA * sumA / count;
        double varB = sumBB - sumB * sumB / count;
        if (varA <= 0 || varB <= 0) return -1;
        return cov / Math.sqrt(varA * varB);
    }

    private static double parabolic(double left, double center, double right) {
        double denominator = left - 2.0 * center + right;
        if (!Double.isFinite(denominator) || Math.abs(denominator) < 1e-12) return 0;
        double offset = 0.5 * (left - right) / denominator;
        if (!Double.isFinite(offset)) return 0;
        return Math.max(-0.5, Math.min(0.5, offset));
    }

    private static final class Plane {
        final int width, height;
        final double[] values;
        Plane(int width, int height, double[] values) {
            this.width = width; this.height = height; this.values = values;
        }
    }

    private static final class Estimate {
        final double dx, dy, confidence, peakMargin;
        final boolean withinSearchRange;
        Estimate(double dx, double dy, double confidence, double peakMargin, boolean withinSearchRange) {
            this.dx = dx; this.dy = dy; this.confidence = confidence;
            this.peakMargin = peakMargin; this.withinSearchRange = withinSearchRange;
        }
    }

    static final class RegionResult {
        final int row, col;
        final double offsetX, offsetY, confidence, peakMargin, deviationFromGlobal;
        final boolean withinSearchRange;
        RegionResult(int row, int col, double offsetX, double offsetY,
                double confidence, double peakMargin, boolean withinSearchRange,
                double deviationFromGlobal) {
            this.row = row; this.col = col; this.offsetX = offsetX; this.offsetY = offsetY;
            this.confidence = confidence; this.peakMargin = peakMargin;
            this.withinSearchRange = withinSearchRange;
            this.deviationFromGlobal = deviationFromGlobal;
        }
    }

    static final class FrameResult {
        final int index;
        final double offsetX, offsetY, confidence, peakMargin;
        final boolean usable;
        final String note;
        final List<RegionResult> regions;
        FrameResult(int index, double offsetX, double offsetY, double confidence,
                double peakMargin, boolean usable, String note) {
            this(index, offsetX, offsetY, confidence, peakMargin, usable, note,
                    new ArrayList<RegionResult>());
        }
        FrameResult(int index, double offsetX, double offsetY, double confidence,
                double peakMargin, boolean usable, String note, List<RegionResult> regions) {
            this.index = index; this.offsetX = offsetX; this.offsetY = offsetY;
            this.confidence = confidence; this.peakMargin = peakMargin;
            this.usable = usable; this.note = note; this.regions = regions;
        }
    }

    static final class SequenceResult {
        final int sampledWidth, sampledHeight;
        final List<FrameResult> frames;
        SequenceResult(int sampledWidth, int sampledHeight, List<FrameResult> frames) {
            this.sampledWidth = sampledWidth; this.sampledHeight = sampledHeight;
            this.frames = frames;
        }
        String report() {
            StringBuilder out = new StringBuilder();
            out.append("MULTI-FRAME RAW REGISTRATION DIAGNOSTICS\n")
                    .append("Method: normalized cross-correlation on one consistent green CFA phase; ")
                    .append("sample grid step=").append(SAMPLE_STEP).append(" sensor pixels.\n")
                    .append("Search range: +/-").append(SEARCH_RADIUS_SAMPLES * SAMPLE_STEP)
                    .append(" sensor pixels; subpixel peak refinement enabled.\n")
                    .append("Peak margin: best correlation minus best distinct peak outside the immediate 3x3 peak neighbourhood; larger is more distinctive.\n")
                    .append("Sample grid: ").append(sampledWidth).append("x").append(sampledHeight).append("\n")
                    .append("Frame offsets are relative to Frame 1; positive X/Y means the matching content ")
                    .append("appears at a larger coordinate in that frame.\n");
            int usable = 0;
            for (FrameResult frame : frames) {
                if (frame.usable) usable++;
                out.append(String.format(Locale.US,
                        "Frame %02d: offsetX=%+.3f px, offsetY=%+.3f px, correlation=%.4f, peakMargin=%.4f, %s — %s\n",
                        frame.index + 1, frame.offsetX, frame.offsetY, frame.confidence, frame.peakMargin,
                        frame.usable ? "CANDIDATE" : "REJECT", frame.note));
                if (!frame.regions.isEmpty()) {
                    out.append("  Spatial consistency grid (3x3; coordinates are CFA sensor pixels):\n");
                    for (RegionResult region : frame.regions) {
                        if (Double.isFinite(region.offsetX) && Double.isFinite(region.offsetY)) {
                            out.append(String.format(Locale.US,
                                    "  Region [%d,%d]: offsetX=%+.3f px, offsetY=%+.3f px, correlation=%.4f, peakMargin=%.4f, deviationFromGlobal=%.3f px, %s\n",
                                    region.row + 1, region.col + 1, region.offsetX, region.offsetY,
                                    region.confidence, region.peakMargin, region.deviationFromGlobal,
                                    region.withinSearchRange ? "IN RANGE" : "SEARCH BOUNDARY"));
                        } else {
                            out.append(String.format(Locale.US,
                                    "  Region [%d,%d]: unavailable — local correlation could not be calculated\n",
                                    region.row + 1, region.col + 1));
                        }
                    }
                }
            }
            out.append("Frames accepted as translation candidates: ").append(usable)
                    .append("/").append(frames.size()).append("\n")
                    .append("IMPORTANT: This is a translation-only diagnostic estimate, not a validated ")
                    .append("fusion transform. Rotation, perspective, rolling shutter, parallax, blur, ")
                    .append("moving subjects and exposure mismatch are not corrected. No DNG samples were modified.\n");
            return out.toString();
        }
    }
}