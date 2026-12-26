# CFA raster reconstruction

## Why the SOF3 dimensions differ from the TIFF raster

The tested Redmi DNG uses a TIFF CFA raster of 4080 × 3060 with one sample per pixel, while its lossless-JPEG strip contains a 2040 × 3060 frame with two 1×1 components. The total sample count matches exactly.

The DNG specification permits the internal lossless-JPEG width, height and component count to differ from the TIFF strip dimensions; CFA images commonly use a different internal geometry so predictors can work across like colors.

For the validated row-interleaved geometry, the implementation requires TIFF BitsPerSample to equal SOF3 precision and CFALayout=1 (rectangular):
- each SOF3 coordinate contributes two consecutive TIFF pixels;
- the two samples are consumed in JPEG SOS scan-component order;
- SOF3 row y maps to TIFF row y;
- jpegX = x / componentCount;
- scanComponent = x % componentCount.

This is a supported mapping for the observed file layout, not a general inference from matching sample counts. Other layouts are rejected.

## CFA color lookup

The DNG CFAPattern values are indices into CFAPlaneColor. For the tested Redmi file:
- CFARepeatPatternDim = [2, 2]
- CFAPattern = [1, 0, 2, 1]
- CFAPlaneColor = [0, 1, 2]
- plane-color codes 0, 1 and 2 mean Red, Green and Blue.

The pattern is:

| Stored row / column | Column 0 | Column 1 |
|---|---|---|
| Row 0 | Green | Red |
| Row 1 | Blue | Green |

The CFA repeat pattern is anchored at the top-left corner of ActiveArea. The reconstructor validates ActiveArea and applies the pattern in stored raster coordinates.

## Current processing boundary

The reconstructed mosaic is retained as source sample data. The downstream single-frame rendering path can:
1. apply supported black/white-level normalization for preview;
2. demosaic using the edge-aware row-streaming implementation;
3. apply the supported DNG camera color transform and render a display RGB preview.

The CFA reconstruction stage itself does not change source samples, apply orientation, register frames or fuse frames.

## Deliberate limits

- Only the validated row-interleaved layout where SOF3 width × components = TIFF width and SOF3 height = TIFF height is accepted.
- The decoder's interleaved output is kept in SOS scan order; components are not treated as RGB channels.
- Orientation values outside the standard 1..8 range are reported and not guessed. The stored raster remains the processing coordinate system.
- DNGs with unsupported layouts, inconsistent CFA tags or invalid ActiveArea are rejected rather than heuristically rearranged.
- BlackLevel, WhiteLevel, LinearizationTable, BlackLevelDelta and opcode constraints are handled by downstream validation; unsupported combinations are rejected for preview rather than silently approximated.

## References

- DNG 1.4 specification: https://www.kronometric.org/phot/processing/DNG/dng_spec_1.4.0.0.pdf
- Adobe DNG SDK lossless-JPEG decoder: https://github.com/yanburman/dng_sdk/blob/master/source/dng_lossless_jpeg.cpp
