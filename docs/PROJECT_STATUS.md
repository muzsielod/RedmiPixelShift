# Project status and development roadmap

This document is the current status reference. Older milestone notes in other documents have been consolidated so that historical implementation descriptions are not mistaken for current limitations.

## Implemented

### Capture and DNG inspection
- Camera2 capability inspection and selection of a RAW-capable rear camera.
- Sequential DNG capture with capture-result/Image timestamp pairing and persisted Storage Access Framework folder access.
- Capability-aware exposure, focus, AWB and OIS request handling; availability and actual result metadata must be checked per device.
- TIFF/DNG metadata inspection with conservative bounds and format validation.
- Supported lossless-JPEG SOF3 strip decoding and reconstruction of the validated row-interleaved CFA raster layout.
- CFA-plane statistics over ActiveArea.

### Single-frame DNG rendering
- Edge-aware Bayer demosaicing with row-streamed RGB output.
- DNG color transform using AnalogBalance, CameraCalibration, dual-illuminant ColorMatrix/ForwardMatrix data and AsShotNeutral-derived white point.
- Camera-to-XYZ D50 and linear-sRGB conversion, preview exposure scaling and sRGB encoding.
- Full-resolution RGB preview and JPEG export for supported DNGs.

This is a constrained DNG rendering implementation, not a complete implementation of every DNG opcode, crop, orientation, profile and rendering intent.

### Multi-frame processing
- JPEG: 2× output reconstruction using reference-frame sharpness selection, affine registration with bounded local residuals, sub-pixel splatting, motion/sample rejection and linear-light fusion. The processing engine uses C++/JNI.
- DNG: experimental same-resolution fusion of independently rendered RGB frames, using green-CFA translation estimates, bilinear alignment and linear-light averaging.
- DNG registration diagnostics: global translation plus independent 3×3 regional estimates.

## Implemented but experimental / validation still required

- JPEG 2× reconstruction quality across varied scenes, lighting, devices and capture sequences.
- DNG color rendering accuracy against a trusted raw converter and varied camera metadata.
- DNG multi-frame fusion quality, registration robustness and memory behavior on real device sequences.
- Whether the local JPEG displacement model handles real capture motion without introducing visible warping or artifacts.
- Performance measurements: report device, source sequence, build/commit, output dimensions, frame acceptance and timing. A single benchmark is not a general performance claim.

## Not currently claimed as complete

- Mechanical or electronically commanded sensor-shift capture.
- Guaranteed 4× resolved detail from a 2×-per-axis output.
- Full DNG specification coverage, including arbitrary CFA layouts, all opcode lists, all profiles, all crop/orientation cases and every compression/storage variant.
- Full projective/rolling-shutter/parallax correction or robust moving-object segmentation in the DNG fusion path.
- True CFA-domain DNG super-resolution or a validated high-resolution RAW reconstruction pipeline.
- Production-grade image-quality certification across devices.

## Recommended next work

1. **Validate JPEG reconstruction quality:** use repeatable tripod/handheld sequences, static detail charts and real scenes; compare against the sharpest source and a conventional upscaled baseline. Inspect aliasing, ringing, false detail, edge consistency and motion artifacts.
2. **Validate DNG color rendering:** compare rendered previews with a reference raw processor using the same DNGs; document known differences and unsupported metadata.
3. **Validate DNG fusion independently:** test registration offsets, regional disagreement, accepted/rejected frame counts, ghosting and noise reduction on multiple sequences. Keep source DNGs immutable.
4. **Improve DNG alignment only after evidence:** consider rotation/affine or local motion models only where regional diagnostics demonstrate a consistent need.
5. **Measure performance and memory:** record peak heap/native memory, device temperature, processing time and output size. Avoid optimizing from a single noisy run.
6. **Consider true RAW super-resolution as a separate milestone:** operate on CFA samples with explicit sampling geometry and a validated reconstruction model; do not describe RGB stacking as pixel-shift reconstruction.

## Regression policy

- Keep original test captures unchanged.
- Store each fused output with its exact diagnostic log and source-frame inventory.
- Never replace a baseline pair until a newer run is reproducible and its quality has been compared.
- Treat CI success as build/test and analysis-script success, not as proof of on-device image quality.
