# DNG color metadata and rendering

The project now goes beyond reporting color tags: supported DNG metadata is used by the single-frame RGB preview renderer to construct a camera-to-display transform. This is still a constrained rendering path, not a complete Adobe Camera Raw-equivalent pipeline.

## Metadata used by the current color transform

- `AsShotNeutral`: camera-neutral values used to estimate the scene white point.
- `AnalogBalance`: per-channel analog gains.
- `ColorMatrix1/2`: camera-to-XYZ calibration matrices used during white-point and dual-illuminant interpolation.
- `CameraCalibration1/2`: calibration matrices interpolated for the selected illuminant.
- `ForwardMatrix1/2`: forward transforms used to build the camera-to-XYZ D50 mapping.
- `CalibrationIlluminant1/2`: illuminant identifiers used to determine interpolation endpoints.

The implementation estimates correlated color temperature from the AsShotNeutral-derived white point, calculates interpolation weight in reciprocal-temperature (mired) space, and interpolates the dual-illuminant matrices. It constructs the transform following the implemented DNG forward-matrix path, then converts XYZ D50 to linear sRGB.

## Preview processing

For supported DNGs, the RGB preview path:
1. validates the supported CFA mosaic and required level metadata;
2. obtains a camera-to-linear-sRGB transform from the DNG color metadata;
3. runs edge-aware demosaicing without modifying the source mosaic;
4. normalizes samples using the validated BlackLevel and WhiteLevel;
5. transforms camera RGB into linear sRGB;
6. estimates a common preview exposure scale using a luminance histogram percentile;
7. clips/encodes the preview to sRGB and supports JPEG export.

The preview exposure adjustment is a display operation. It does not modify the source DNG or CFA samples.

## Metadata inspected but not fully rendered

The inspector also reports tags such as ReductionMatrix, AsShotWhiteXY, BaselineExposure, NoiseProfile and other DNG metadata. Reporting a tag does not mean that it is applied to the preview.

The current renderer does not claim full support for:
- arbitrary DNG opcode lists and lens/geometry corrections;
- all profile, tone-curve and rendering-intent behavior;
- all default crop and orientation handling;
- every CFA, BlackLevel/WhiteLevel or linearization configuration;
- all possible illuminant definitions (custom illuminant code 255 requires explicit handling and is rejected by the current transform).

## Validation guidance

Compare the exported preview against a trusted raw processor using the same original DNG, matching white balance and a neutral/standard rendering where possible. Record the DNG, app commit, preview export and reference export. Differences can arise from profile selection, tone curves, exposure, crop/orientation and unsupported opcode processing; do not interpret a visually plausible preview as proof of complete DNG color fidelity.

## Key distinction

CFA reconstruction recovers the stored sensor sample arrangement. Demosaicing estimates missing color samples. The DNG color transform maps camera RGB to a display color space. These are separate stages, and success in one stage does not validate the others.
