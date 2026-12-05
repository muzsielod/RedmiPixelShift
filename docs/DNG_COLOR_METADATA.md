# DNG color-calibration metadata validation

This stage reads and reports the DNG tags needed to plan a later color-rendering pipeline. It does not apply white balance, interpolate dual-illuminant matrices, demosaic, or convert camera-native values to XYZ/sRGB.

## Tags reported

- `ColorMatrix1/2` and `CalibrationIlluminant1/2`
- `CameraCalibration1/2`
- `ForwardMatrix1/2`
- `ReductionMatrix1/2`
- `AnalogBalance`
- `AsShotNeutral` and `AsShotWhiteXY`
- `BaselineExposure`
- `NoiseProfile`

## Validation

- 3×3 ColorMatrix, CameraCalibration and ForwardMatrix values must be TIFF SRATIONAL arrays with exactly nine finite values and a non-singular matrix.
- AnalogBalance and AsShotNeutral must be three positive TIFF RATIONAL values.
- AsShotWhiteXY must be two positive TIFF RATIONAL values whose sum is below one.
- BaselineExposure must be one finite TIFF SRATIONAL value.
- CalibrationIlluminant values are checked for TIFF SHORT type, a single value and a recognized DNG illuminant code range. The numeric code is retained in the report.
- NoiseProfile must be a TIFF DOUBLE array containing an even number of finite, non-negative scale/offset values.

Missing optional tags are reported as absent rather than inferred. Matrix/illuminant pair completeness is reported separately. Unknown illuminant codes are surfaced as unrecognized, not silently mapped.

## Rendering boundary

A valid tag payload is not proof that the full DNG color pipeline can be applied. Dual-illuminant interpolation, camera calibration, analog balance, white balance, forward-matrix selection, baseline exposure, opcode processing and profile handling require coordinated interpretation. This stage therefore labels color rendering as **not applied**. The decoded CFA samples remain unchanged.
