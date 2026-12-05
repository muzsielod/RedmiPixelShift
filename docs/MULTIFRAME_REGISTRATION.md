# Multi-frame RAW registration diagnostics

This milestone adds a first, diagnostic-only translation estimate for a selected sequence of DNG files.

## Method

- Decode each selected DNG through the existing bounded lossless-JPEG decoder and validated CFA reconstruction.
- Require matching raster dimensions, ActiveArea, CFA repeat geometry, pattern and plane-colour mapping.
- Extract one consistent green CFA phase. This avoids correlating red, blue and green photosites as if they were interchangeable.
- Build a sampled plane at a 2-sensor-pixel interval and calculate zero-mean normalized cross-correlation over a central patch.
- Search translations up to +/-32 sensor pixels in each axis.
- Refine the correlation peak with a one-dimensional parabolic fit in X and Y to estimate fractional-pixel offsets.

## Interpretation

Frame 1 is the reference and is assigned (0,0). Other offsets describe the candidate translation that best aligns the selected green-phase samples with the reference. Correlation is a diagnostic confidence score, not a probability.
The report also includes `peakMargin`: the best correlation minus the strongest distinct peak outside the immediate 3x3 neighbourhood of the winning peak. A larger margin indicates a more distinctive match; a small margin suggests competing alignments. This is diagnostic only and is not yet used as an automatic acceptance threshold.

For each non-reference frame, the analyzer also estimates translation independently in a 3x3 grid of spatial patches. Each local offset is reported with its correlation, peak margin and distance from the global translation estimate. Agreement across the image supports a simple translation model; disagreement can reveal rotation, parallax, rolling-shutter effects, moving content or weak/ambiguous texture. These local values are diagnostics only: there is deliberately no hard-coded spatial-consistency threshold and no frame is approved for fusion by this check.

The current implementation is intentionally limited to translation. It does not estimate rotation, scale, perspective, rolling-shutter deformation or local optical flow. It does not detect or remove moving objects, estimate blur, resample pixels, fuse frames or produce a higher-resolution image.

A frame marked CANDIDATE passed the correlation threshold and its best match did not land on the search boundary. A peak at the boundary is rejected because the true translation may lie outside the configured search range. Even a CANDIDATE is not approved for fusion. Scenes with weak texture, repeated patterns, parallax, exposure changes or motion can produce misleading matches.

## Device test

1. Install the debug APK from this PR's GitHub Actions artifact.
2. Capture an 8-frame RAW/DNG sequence of a detailed, stationary subject. Keep the phone as steady as possible but do not deliberately pan.
3. Select all eight DNG files from that one sequence using **Analyze / register selected DNG frames**.
4. Save the report.
5. Repeat with a second 8-frame sequence, ideally with a different detailed subject.

Record the per-frame X/Y offsets, correlation scores, peak margins and all nine spatial patch estimates. Pay particular attention to whether patch offsets agree with the global estimate and whether local correlation peaks are themselves distinctive.

## Safety

Original DNG files and decoded CFA mosaics are read-only. Registration runs on sampled green-phase values only. No source pixels are changed and no fusion is attempted.
