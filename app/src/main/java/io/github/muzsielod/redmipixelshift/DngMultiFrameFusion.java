package io.github.muzsielod.redmipixelshift;

import android.graphics.Bitmap;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Same-resolution multi-frame RAW fusion prototype.
 *
 * Each DNG is independently rendered with its own validated DNG colour profile.
 * Frames are translated using the green-CFA registration estimate, then
 * accumulated in linear-light RGB. This is a denoising/stacking prototype,
 * not yet a true super-resolution reconstruction: rotation, rolling shutter,
 * parallax, moving subjects and local warps are not corrected.
 */
final class DngMultiFrameFusion {
    private DngMultiFrameFusion() {}

    static Result fuse(List<DngMetadataInspector.Analysis> analyses) throws IOException {
        if (analyses == null || analyses.size() < 2 || analyses.size() > 8) {
            throw new IOException("Select between 2 and 8 compatible DNG frames.");
        }
        List<DngCfaReconstructor.Mosaic> mosaics = new ArrayList<>();
        for (DngMetadataInspector.Analysis analysis : analyses) {
            if (analysis == null || analysis.mosaic == null) {
                throw new IOException("Every selected file must contain a supported decoded CFA mosaic.");
            }
            mosaics.add(analysis.mosaic);
        }

        DngFrameRegistration.SequenceResult registration = DngFrameRegistration.analyze(mosaics);
        List<DngFrameRegistration.FrameResult> frames = registration.frames;
        List<Integer> accepted = new ArrayList<>();
        accepted.add(0);
        for (int i = 1; i < frames.size(); i++) {
            DngFrameRegistration.FrameResult frame = frames.get(i);
            if (frame.usable && Double.isFinite(frame.offsetX) && Double.isFinite(frame.offsetY)) {
                accepted.add(i);
            }
        }
        if (accepted.size() < 2) {
            throw new IOException("Only the reference frame passed registration. Capture a steadier sequence with more matching detail; no fused image was produced.");
        }

        Bitmap accumulator = DngRgbPreviewRenderer.render(analyses.get(0));
        int width = accumulator.getWidth();
        int height = accumulator.getHeight();
        byte[] counts = new byte[width * height];
        java.util.Arrays.fill(counts, (byte) 1);
        int fusedFrames = 1;
        try {
            for (int acceptedIndex = 1; acceptedIndex < accepted.size(); acceptedIndex++) {
                int frameIndex = accepted.get(acceptedIndex);
                DngFrameRegistration.FrameResult estimate = frames.get(frameIndex);
                Bitmap moving = DngRgbPreviewRenderer.render(analyses.get(frameIndex));
                try {
                    if (moving.getWidth() != width || moving.getHeight() != height) {
                        throw new IOException("DNG frames have different rendered dimensions.");
                    }
                    blendTranslated(accumulator, moving, counts, estimate.offsetX, estimate.offsetY);
                    fusedFrames++;
                } finally {
                    moving.recycle();
                }
            }
            StringBuilder report = new StringBuilder();
            report.append("MULTI-FRAME RAW FUSION PROTOTYPE\n")
                    .append("Output: ").append(width).append("x").append(height).append(" JPEG-ready RGB\n")
                    .append("Frames selected: ").append(analyses.size()).append("\n")
                    .append("Frames fused: ").append(fusedFrames).append("/").append(analyses.size()).append("\n")
                    .append("Method: green-CFA translation registration, bilinear alignment, linear-light RGB averaging.\n")
                    .append("Rejected frames: ");
            int rejected = 0;
            for (int i = 1; i < frames.size(); i++) {
                if (!accepted.contains(i)) {
                    if (rejected++ > 0) report.append(", ");
                    report.append(i + 1);
                }
            }
            report.append(rejected == 0 ? "none" : "")
                    .append("\n")
                    .append("This prototype combines frames at the original sensor resolution. It can reduce random noise; it does not yet claim increased spatial resolution.\n")
                    .append("Alignment is translation-only. Motion, parallax, rolling shutter, rotation and local deformation can cause ghosting.\n");
            return new Result(accumulator, report.toString(), fusedFrames);
        } catch (IOException | RuntimeException | OutOfMemoryError error) {
            if (!accumulator.isRecycled()) accumulator.recycle();
            if (error instanceof IOException) throw (IOException) error;
            throw new IOException("Multi-frame fusion failed: " + error.getMessage(), error);
        }
    }

    private static void blendTranslated(Bitmap reference, Bitmap moving, byte[] counts,
            double offsetX, double offsetY) throws IOException {
        int width = reference.getWidth();
        int height = reference.getHeight();
        int[] referenceRow = new int[width];
        int[] movingTop = new int[width];
        int[] movingBottom = new int[width];
        int[] outputRow = new int[width];
        for (int y = 0; y < height; y++) {
            double sy = y + offsetY;
            int y0 = (int) Math.floor(sy);
            double fy = sy - y0;
            if (y0 < 0 || y0 + 1 >= height) continue;
            moving.getPixels(movingTop, 0, width, 0, y0, width, 1);
            moving.getPixels(movingBottom, 0, width, 0, y0 + 1, width, 1);
            reference.getPixels(referenceRow, 0, width, 0, y, width, 1);
            System.arraycopy(referenceRow, 0, outputRow, 0, width);
            for (int x = 0; x < width; x++) {
                double sx = x + offsetX;
                int x0 = (int) Math.floor(sx);
                if (x0 < 0 || x0 + 1 >= width) continue;
                double fx = sx - x0;
                int p00 = movingTop[x0], p10 = movingTop[x0 + 1];
                int p01 = movingBottom[x0], p11 = movingBottom[x0 + 1];
                int sample = bilinear(p00, p10, p01, p11, fx, fy);
                int index = y * width + x;
                int count = counts[index] & 0xff;
                outputRow[x] = averageLinear(referenceRow[x], sample, count);
                if (count < 255) counts[index] = (byte) (count + 1);
            }
            reference.setPixels(outputRow, 0, width, 0, y, width, 1);
        }
    }

    private static int bilinear(int p00, int p10, int p01, int p11, double fx, double fy) {
        int a = interpolateChannel((p00 >>> 16) & 255, (p10 >>> 16) & 255,
                (p01 >>> 16) & 255, (p11 >>> 16) & 255, fx, fy);
        int b = interpolateChannel((p00 >>> 8) & 255, (p10 >>> 8) & 255,
                (p01 >>> 8) & 255, (p11 >>> 8) & 255, fx, fy);
        int c = interpolateChannel(p00 & 255, p10 & 255, p01 & 255, p11 & 255, fx, fy);
        return 0xff000000 | (a << 16) | (b << 8) | c;
    }

    private static int interpolateChannel(int a, int b, int c, int d, double fx, double fy) {
        double top = a * (1.0 - fx) + b * fx;
        double bottom = c * (1.0 - fx) + d * fx;
        return clamp((int) Math.round(top * (1.0 - fy) + bottom * fy));
    }

    private static int averageLinear(int first, int second, int count) {
        int r = average((first >>> 16) & 255, (second >>> 16) & 255, count);
        int g = average((first >>> 8) & 255, (second >>> 8) & 255, count);
        int b = average(first & 255, second & 255, count);
        return 0xff000000 | (r << 16) | (g << 8) | b;
    }

    private static int average(int a, int b, int count) {
        double la = srgbToLinear(a / 255.0);
        double lb = srgbToLinear(b / 255.0);
        double mean = (la * count + lb) / (count + 1.0);
        return clamp((int) Math.round(linearToSrgb(mean) * 255.0));
    }

    private static double srgbToLinear(double value) {
        return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    }

    private static double linearToSrgb(double value) {
        value = Math.max(0.0, Math.min(1.0, value));
        return value <= 0.0031308 ? value * 12.92
                : 1.055 * Math.pow(value, 1.0 / 2.4) - 0.055;
    }

    private static int clamp(int value) {
        return Math.max(0, Math.min(255, value));
    }

    static final class Result {
        final Bitmap bitmap;
        final String report;
        final int fusedFrames;
        Result(Bitmap bitmap, String report, int fusedFrames) {
            this.bitmap = bitmap;
            this.report = report;
            this.fusedFrames = fusedFrames;
        }
    }
}
