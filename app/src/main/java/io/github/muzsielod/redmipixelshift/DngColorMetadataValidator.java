package io.github.muzsielod.redmipixelshift;

/** Validation helpers for DNG color-calibration tag payloads. */
final class DngColorMetadataValidator {
    private DngColorMetadataValidator() {}

    static String validateRationalVector(int actualType, long actualCount,
            int expectedType, int expectedCount, double[] values, boolean requirePositive) {
        if (actualType != expectedType) return "INVALID — TIFF type " + actualType
                + ", expected " + expectedType;
        if (actualCount != expectedCount || values == null || values.length != expectedCount) {
            return "INVALID — expected exactly " + expectedCount + " rational value(s)";
        }
        for (double value : values) {
            if (!Double.isFinite(value)) return "INVALID — non-finite value or zero denominator";
            if (requirePositive && value <= 0) return "INVALID — values must be positive";
        }
        if (expectedCount == 2 && requirePositive && values[0] + values[1] >= 1.0) {
            return "INVALID — chromaticity x+y must be below 1";
        }
        return "VALID";
    }

    static String validateMatrix3x3(int actualType, long actualCount, double[] values) {
        if (actualType != 10) return "INVALID — expected TIFF SRATIONAL type 10";
        if (actualCount != 9 || values == null || values.length != 9) {
            return "INVALID — expected exactly nine SRATIONAL values (3x3)";
        }
        for (double value : values) {
            if (!Double.isFinite(value)) return "INVALID — non-finite value or zero denominator";
        }
        double determinant =
                values[0] * (values[4] * values[8] - values[5] * values[7])
              - values[1] * (values[3] * values[8] - values[5] * values[6])
              + values[2] * (values[3] * values[7] - values[4] * values[6]);
        if (!Double.isFinite(determinant) || Math.abs(determinant) < 1e-18) {
            return "INVALID — matrix is singular or numerically degenerate";
        }
        return "VALID — non-singular 3x3 matrix";
    }

    static String validateIlluminant(int actualType, long actualCount, long value) {
        if (actualType != 3) return "INVALID — expected TIFF SHORT type 3";
        if (actualCount != 1) return "INVALID — expected exactly one value";
        switch ((int) value) {
            case 0: case 1: case 2: case 3: case 4:
            case 9: case 10: case 11: case 12: case 13: case 14: case 15:
            case 17: case 18: case 19: case 20: case 21: case 22: case 23: case 24:
                return "VALID — illuminant code " + value;
            default:
                return "UNRECOGNIZED — illuminant code " + value;
        }
    }

    static String validateNoiseProfile(int actualType, long actualCount, double[] values) {
        if (actualType != 12) return "INVALID — expected TIFF DOUBLE type 12";
        if (actualCount > 4096) return "NOT EVALUATED — NoiseProfile exceeds the 4096-value inspection cap";
        if (actualCount < 2 || (actualCount & 1) != 0
                || values == null || values.length != actualCount) {
            return "INVALID — expected an even number of scale/offset values";
        }
        for (double value : values) {
            if (!Double.isFinite(value) || value < 0) {
                return "INVALID — values must be finite and non-negative";
            }
        }
        return "VALID — " + values.length + " finite, non-negative values";
    }
}
