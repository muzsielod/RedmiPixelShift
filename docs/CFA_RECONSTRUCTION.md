# CFA raster reconstruction

## Why the SOF3 dimensions differ from the TIFF raster

The Redmi DNG uses a TIFF CFA raster of 4080 × 3060 with one sample per pixel, while its lossless-JPEG strip contains a 2040 × 3060 frame with two 1×1 components. The total sample count matches exactly.

The DNG specification permits the internal lossless-JPEG width, height and component count to differ from the TIFF strip dimensions; it requires the total sample count to match. It specifically notes that CFA images commonly use a different internal geometry so predictors can work across like colors.

For this observed geometry, the supported raster mapping is row interleaving. The implementation additionally requires TIFF BitsPerSample to equal SOF3 precision and CFALayout=1 (rectangular):

- each SOF3 coordinate contributes two consecutive TIFF pixels;
- the two samples are consumed in JPEG SOS scan-component order;
- SOF3 row y maps to TIFF row y;
- jpegX = x / componentCount;
- scanComponent = x % componentCount.

The Adobe DNG SDK's lossless-JPEG decoder writes each decoded row as numCol * numComp sequential 16-bit samples (PmPutRow in dng_lossless_jpeg.cpp), which supports this row-interleaved interpretation. This is not a claim that the JPEG components are RGB channels.

## CFA color lookup

The DNG CFAPattern values are indices into CFAPlaneColor. For the Redmi file:

- CFARepeatPatternDim = [2, 2]
- CFAPattern = [1, 0, 2, 1]
- CFAPlaneColor = [0, 1, 2]
- CFAPlaneColor codes 0, 1 and 2 mean Red, Green and Blue.

The pattern is therefore:

| Stored row / column | Column 0 | Column 1 |
|---|---|---|
| Row 0 | Green | Red |
| Row 1 | Blue | Green |

The CFA repeat pattern is anchored at the top-left corner of ActiveArea, not assumed to be anchored at TIFF coordinate (0,0) in every file. The reconstructor validates ActiveArea and applies the pattern in stored raster coordinates.

## Deliberate limits

- Only row-interleaved layouts where SOF3 width × components = TIFF width and SOF3 height = TIFF height are accepted. Matching total sample count alone is not enough to infer placement.
- The decoder's interleaved output is kept in SOS scan order. The components are not treated as RGB channels.
- Orientation is reported but not applied. The user's DNG reports Orientation=9, outside the standard TIFF/DNG values 1..8; stored raster coordinates are retained rather than guessing a transform.
- CFA values are not black-level-subtracted, white-balanced, clamped, demosaiced, aligned or fused.
- Per-plane statistics are calculated only over ActiveArea. Threshold comparisons are emitted only when the current metadata checks establish one uniform BlackLevel, one WhiteLevel, one sample per pixel, and no LinearizationTable or BlackLevelDelta tags.

## References

- DNG 1.4 specification, Compression tag: https://www.kronometric.org/phot/processing/DNG/dng_spec_1.4.0.0.pdf (lossless-JPEG internal geometry and CFA rationale).
- Adobe DNG SDK lossless-JPEG decoder: https://github.com/yanburman/dng_sdk/blob/master/source/dng_lossless_jpeg.cpp (PmPutRow writes each decoded row as numCol * numComp sequential samples).
