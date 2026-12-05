package io.github.muzsielod.redmipixelshift;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;

import org.junit.Test;

public class DngColorMetadataValidatorTest {
    @Test
    public void acceptsFiniteNonSingularThreeByThreeSrationalMatrix() {
        String result = DngColorMetadataValidator.validateMatrix3x3(
                10, 9, new double[]{1, 0, 0, 0, 1, 0, 0, 0, 1});
        assertTrue(result, result.startsWith("VALID"));
    }

    @Test
    public void rejectsWrongMatrixTypeCountAndSingularMatrix() {
        assertTrue(DngColorMetadataValidator.validateMatrix3x3(
                5, 9, new double[9]).startsWith("INVALID"));
        assertTrue(DngColorMetadataValidator.validateMatrix3x3(
                10, 8, new double[8]).startsWith("INVALID"));
        assertTrue(DngColorMetadataValidator.validateMatrix3x3(
                10, 9, new double[9]).startsWith("INVALID"));
    }

    @Test
    public void validatesAsShotNeutralAndRejectsNonPositiveValues() {
        assertEqualsValid(DngColorMetadataValidator.validateRationalVector(
                5, 3, 5, 3, new double[]{0.5, 1.0, 0.4}, true));
        assertTrue(DngColorMetadataValidator.validateRationalVector(
                5, 3, 5, 3, new double[]{0.5, 0.0, 0.4}, true).startsWith("INVALID"));
    }

    @Test
    public void validatesWhiteChromaticityBounds() {
        assertEqualsValid(DngColorMetadataValidator.validateRationalVector(
                5, 2, 5, 2, new double[]{0.3127, 0.3290}, true));
        assertTrue(DngColorMetadataValidator.validateRationalVector(
                5, 2, 5, 2, new double[]{0.7, 0.4}, true).startsWith("INVALID"));
    }

    @Test
    public void validatesIlluminantAndNoiseProfilePayloads() {
        assertTrue(DngColorMetadataValidator.validateIlluminant(3, 1, 21).startsWith("VALID"));
        assertTrue(DngColorMetadataValidator.validateIlluminant(3, 1, 5).startsWith("UNRECOGNIZED"));
        assertTrue(DngColorMetadataValidator.validateIlluminant(3, 1, 16).startsWith("UNRECOGNIZED"));
        assertTrue(DngColorMetadataValidator.validateIlluminant(3, 1, 99).startsWith("UNRECOGNIZED"));
        assertTrue(DngColorMetadataValidator.validateNoiseProfile(
                12, 4, new double[]{0.001, 0.02, 0.002, 0.03}).startsWith("VALID"));
        assertTrue(DngColorMetadataValidator.validateNoiseProfile(
                12, 2, new double[]{-0.1, 0.02}).startsWith("INVALID"));
    }

    private static void assertEqualsValid(String result) {
        assertFalse(result, result.startsWith("INVALID"));
        assertTrue(result, result.startsWith("VALID"));
    }
}
