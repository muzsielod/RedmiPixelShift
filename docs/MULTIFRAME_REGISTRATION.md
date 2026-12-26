# Multi-frame DNG registration and fusion

This document covers the experimental DNG path. Do not confuse it with the separate JPEG 2× super-resolution implementation.

## Registration method

- Decode each selected DNG through the supported lossless-JPEG decoder and validated CFA reconstruction.
- Require matching raster dimensions, ActiveArea, CFA repeat geometry, pattern and plane-colour mapping.
- Extract one consistent green CFA phase so red, blue and green photosites are not correlated as if interchangeable.
- Build a sampled plane at a two-sensor-pixel interval and calculate zero-mean normalized cross-correlation over a central patch.
- Search translations up to ±32 sensor pixels in each axis and refine the correlation peak with a parabolic fit.
- Analyze a 3×3 grid of spatial patches independently. Local/global disagreement is diagnostic evidence of non-translation motion, parallax, rolling-shutter effects, moving content or ambiguous texture.

Correlation is a diagnostic score, not a probability. The global estimate and regional estimates are not a full motion model.

## Current DNG fusion prototype

The current same-resolution prototype consumes the global green-phase translation estimates:
1. it accepts the reference frame and non-reference frames whose registration estimate passes the configured confidence/search-boundary checks;
2. renders each accepted DNG independently through the supported DNG RGB preview pipeline;
3. aligns moving RGB frames to the reference with bilinear sampling;
4. averages corresponding RGB values in linear light;
5. reports selected/fused/rejected frame counts and the translation-only method.

The output has the original rendered dimensions. It is intended as an experimental stacking/denoising path, not super-resolution and not raw-CFA-domain reconstruction. The regional 3×3 diagnostics are reported but are not used to warp the fusion output.

## Known limitations

- Translation-only alignment; no rotation, scale, projective transform, optical flow or local warp is applied during fusion.
- No robust moving-subject segmentation; moving content can ghost.
- Parallax and rolling-shutter deformation are not corrected.
- Each DNG is rendered independently before fusion, so differences in exposure, color metadata or preview rendering can affect the blend.
- Bilinear resampling softens detail and can reduce pixel-level sharpness.
- Registration confidence thresholds are heuristic and require validation across scenes and devices.
- The prototype does not increase output dimensions or claim additional resolved detail.

## Device validation

1. Capture a sequence of 4 or 8 DNG frames of a detailed, static subject with stable lighting.
2. Analyze/register the selected sequence and save the diagnostic report.
3. Inspect global X/Y offsets, correlation, peak margin and all nine regional estimates.
4. Run the DNG fusion prototype if available in the installed build; retain its report and exported output.
5. Compare the fused output with the reference frame at 100% and inspect edges, texture, ghosting and noise.
6. Repeat with a second scene. Include source files, app commit, reports and outputs when reporting a result.

A frame accepted by the current correlation gate is only accepted by this prototype's heuristic. It is not a guarantee of correct alignment or image quality.
