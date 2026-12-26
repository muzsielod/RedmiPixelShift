TestImageFolder — retained JPEG reconstruction regression set

## Purpose

This folder preserves an eight-frame Redmi Note 14 Pro+ JPEG sequence and selected fused outputs/logs for repeatable quality and performance comparisons. Keep the original source JPEGs unchanged.

## Source sequence

- RedmiPixelShift_JPEG_20261206_115624_039_01.jpg
- RedmiPixelShift_JPEG_20261206_115624_039_02.jpg
- RedmiPixelShift_JPEG_20261206_115624_039_03.jpg
- RedmiPixelShift_JPEG_20261206_115624_039_04.jpg
- RedmiPixelShift_JPEG_20261206_115624_039_05.jpg
- RedmiPixelShift_JPEG_20261206_115624_039_06.jpg
- RedmiPixelShift_JPEG_20261206_115624_039_07.jpg
- RedmiPixelShift_JPEG_20261206_115624_039_08.jpg

## Recorded reconstruction result

The retained diagnostic log `RedmiPixelShift-diagnostic-log (7).txt` records:
- 6120 × 8160 output (49.94 MP), i.e. 2× width and height relative to the 3060 × 4080 source raster;
- 8 input frames inspected and 7 frames combined (frame 1 rejected by the relative sharpness gate);
- reference frame 6, selected by Laplacian-variance sharpness;
- all four half-pixel sampling phase bins observed;
- 99.9% output coverage by weighted source samples and 99.9% with contributions from more than one actual captured frame (reference enlargement is not counted as another captured frame);
- 754 source samples rejected by motion/inconsistency checks;
- reported processing time: 11.029 seconds.

These are measurements from this one retained run, not general performance or image-quality guarantees. A 2×-per-axis output does not guarantee four times the resolved detail. Actual gain depends on sub-pixel sampling diversity, optics, focus, motion, JPEG processing and reconstruction artifacts.

## Historical performance notes

Earlier retained notes recorded a pre-PR #42 baseline at 76.403 s and a post-PR #42 run at 88.406 s, with a large per-frame timing outlier. Those timings are historical and must not be presented as the current run's performance. Keep the corresponding historical output/log pairs if they remain in the folder.

## Regression procedure

1. Use the same eight source frames and the same app/build when comparing algorithm changes.
2. Retain each fused JPEG with its matching diagnostic log.
3. Record commit SHA, device, Android version, output dimensions, accepted/rejected frames and total processing time.
4. Compare at 100% against the sharpest source and a conventional upscaled baseline. Inspect fine texture, aliasing, ringing, edge halos, ghosting, false detail and local geometric consistency.
5. Repeat runs to identify thermal/cache variability before claiming a performance improvement.
6. Do not replace the baseline pair until a newer result has been reviewed and is reproducible.

The CI image-analysis workflow runs `tools/analyze_test_images.py` against the folder and publishes an artifact. CI analysis is a regression aid; it is not a substitute for visual review.
