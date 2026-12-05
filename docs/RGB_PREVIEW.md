# Diagnostic RGB preview

The app can render a full-resolution JPEG preview from a supported DNG CFA mosaic.

## Processing path

1. Decode the supported lossless-JPEG SOF3 strip.
2. Reconstruct the stored CFA mosaic using the validated DNG geometry and CFA tags.
3. Require a 2×2 Bayer arrangement, uniform BlackLevel, a single WhiteLevel, and no unprocessed LinearizationTable, BlackLevelDelta or DNG opcode lists.
4. Demosaic by streaming one RGB row at a time; the original CFA sample buffer is read-only.
5. Apply display-only black-level subtraction, DNG AsShotNeutral white-balance gains normalized to green, one common auto-exposure scale based on the 99.5th percentile of white-balanced mosaic samples, per-channel clipping to the validated display range, and the sRGB transfer function.
6. Show the full-resolution image in the app and allow JPEG export through Android's document picker.

## Important color limitations

The output is still a diagnostic camera-space RGB preview, not a color-accurate DNG rendering. It applies AsShotNeutral when present and valid, but does not yet apply AnalogBalance, CameraCalibration, ColorMatrix, ForwardMatrix, BaselineExposure, dual-illuminant interpolation, default crop or orientation transforms. Optional later-stage DNG opcodes may be skipped only under the explicit preview policy; those lens/geometry corrections are not represented. If AsShotNeutral is absent, the preview reports that no DNG white balance was applied. The app labels the result as white-balanced camera-space RGB, not calibrated sRGB.

The common exposure scale changes only the preview pixels. The decoded CFA samples and source DNG are never changed. DNGs with non-uniform black levels, missing/unsupported white levels, linearization, black-level deltas or unprocessed opcode lists are rejected instead of guessed.
