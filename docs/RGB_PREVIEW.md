# DNG RGB preview and JPEG export

The app can render a full-resolution RGB preview from a supported DNG CFA mosaic and export it as JPEG. The preview path includes edge-aware demosaicing and a constrained DNG camera-color transform.

## Processing path

1. Decode the supported lossless-JPEG SOF3 strip.
2. Reconstruct the stored CFA mosaic using the validated DNG geometry and CFA tags.
3. Validate the supported 2×2 Bayer arrangement, ActiveArea, uniform BlackLevel, a single WhiteLevel, and the absence of unsupported linearization/delta-level or unprocessed opcode conditions.
4. Demosaic by streaming one RGB row at a time; the original CFA sample buffer is read-only.
5. Normalize using the validated black and white levels.
6. Build a DNG camera-to-XYZ D50 / linear-sRGB transform using AnalogBalance, CameraCalibration, ColorMatrix, ForwardMatrix, AsShotNeutral and dual-illuminant interpolation.
7. Apply a common preview exposure scale based on a luminance histogram percentile, then encode to sRGB.
8. Display the full-resolution image in the app and allow JPEG export through Android's document picker.

## Color and rendering limitations

This is a constrained DNG rendering pipeline, not a complete Adobe Camera Raw clone or a guarantee of colorimetric equivalence. The renderer does not claim full handling of arbitrary opcode lists, lens/geometry corrections, all profile and tone-curve behavior, every crop/orientation case or every DNG calibration-illuminant definition. Custom illuminant code 255 is not handled by the current transform.

The preview exposure scale changes only preview pixels. The decoded CFA samples and source DNG are never changed. DNGs with unsupported CFA geometry, invalid/missing required level metadata, unsupported linearization or unprocessed opcode conditions are rejected rather than guessed.

## Validation

For color validation, compare an exported preview against a trusted raw processor using the same DNG and as closely matched white balance, exposure and rendering settings as possible. Preserve the source DNG, app commit, exported JPEG and reference export. Evaluate color, highlight handling, shadow noise, edge artifacts, crop and orientation independently.

A successful preview proves that this file passed the app's supported decode/reconstruction/rendering path; it does not prove universal DNG compatibility or final photographic accuracy.
