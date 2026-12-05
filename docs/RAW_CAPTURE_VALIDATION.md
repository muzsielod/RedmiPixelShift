# RAW / DNG capture validation

This milestone adds a device-side validation path. It is not the super-resolution or fusion implementation.

## How to test on the Redmi Note 14 Pro+

1. Install the debug APK from the GitHub Actions artifact.
2. Open **Redmi Pixel Shift** and grant camera permission.
3. Tap **Choose DNG save folder** and select a folder with enough free space.
4. Start with **Capture 4 RAW / DNG frames**. Keep the phone still and point it at a well-lit, detailed, static scene.
5. Wait for the completion message. Do not leave the app while the capture is running.
6. Confirm that four .dng files were created in the selected folder.
7. Repeat with **Capture 8 RAW / DNG frames**.
8. Tap **Save report (.txt)** and share the report together with the DNG files (or a small representative subset if file size is large).

## What the app does

- Selects the rear camera that advertises the Camera2 RAW capability.
- Selects its largest standard RAW_SENSOR output size.
- Creates a session with one RAW output stream, consistent with the reported RAW=1 simultaneous-stream limit.
- Takes one metering/focus-baseline frame, then sequentially captures the requested number of DNG frames.
- Where the request keys and device characteristics permit, it fixes exposure time and ISO from the baseline result, locks focus at the reported lens focus distance, locks auto white balance, and requests OIS off when the camera exposes that mode.
- Enables the lens-shading map result when the camera exposes that request key, as recommended for higher-quality DNG metadata.
- Pairs each RAW Image with its TotalCaptureResult using the sensor timestamp before writing through Android DngCreator.
- Deletes a partially created document if DNG writing fails.
- Saves each frame separately using the Storage Access Framework. The selected folder permission is persisted when the document provider supports it.
- Adds exposure, ISO, focus distance, frame duration, AE/AWB state, OIS mode and sensor timestamp to the on-screen/savable report.

## Validation limits

- This is a sequential capture test, not a promise of a particular burst frame rate. The app waits for each DNG write before submitting the next capture.
- The metering frame is discarded; only the requested 4 or 8 subsequent frames are saved.
- Manual exposure, focus lock, AWB lock and OIS-off are capability-aware. If a key is not exposed, the request uses the available automatic behavior; inspect the saved per-frame metadata rather than assuming a lock succeeded.
- OIS-off is requested only if reported as an available mode and exposed as a request key. It is not a sensor-shift command.
- DNG file creation validates that Android can deliver RAW pixels and matching capture metadata. It does not yet validate Bayer alignment, subpixel motion, demosaicing quality or super-resolution.
- The app does not currently estimate alignment or fuse frames.
- Test first on a static, well-lit subject. Avoid moving subjects, flickering light and long exposures for the initial validation.

## What to send back

Send the updated .txt report and, if possible, one or more DNG files. We need to verify that the files open, inspect their CFA/Bayer metadata and compare exposure/focus consistency before designing the alignment and fusion stages.


## DNG metadata analysis milestone

The current development build adds **Analyze selected DNG frames**. Use Android's document picker to select the 4- or 8-frame DNG sequence. The inspector reads each selected file independently and appends a report that can be saved with **Save report (.txt)**.

The inspector is intentionally metadata-only at this stage. It validates classic TIFF byte order and IFD bounds, and reports the primary-IFD dimensions, bit depth, compression, photometric interpretation, strip/tile storage indicators, orientation, CFA pattern tags, DNG version, black/white levels and crop/active-area tags when present. It applies a 128 MiB per-file read limit and rejects BigTIFF rather than guessing.

It does **not** decode pixel samples, apply black-level subtraction, demosaic, estimate motion or fuse frames. Those operations must wait until the actual DNG layout and CFA metadata are confirmed. Rational-valued tags are currently reported as present but not numerically decoded. Thumbnail/SubIFD pixel data is not used.

### What to test in this milestone

1. Install the next debug APK.
2. Tap **Analyze selected DNG frames**.
3. Select all four DNG files from one successful sequence (multi-select in the document picker).
4. Repeat for the eight-frame sequence.
5. Save the report and share it. No new camera capture is required.

The key acceptance checks are that all files parse without an out-of-bounds error, dimensions and CFA metadata agree across a sequence, and the reported storage/compression layout is consistent. A successful metadata report is not yet proof that RAW sample decoding or super-resolution works.


## CFA raster reconstruction milestone

The inspector now attempts a conservative CFA raster reconstruction after SOF3 decoding. It accepts only the verified row-interleaved layout where:

- TIFF PhotometricInterpretation is CFA (32803) and SamplesPerPixel is 1.
- TIFF BitsPerSample equals SOF3 precision, and CFALayout is rectangular (1).
- SOF3 decoded height equals TIFF ImageLength.
- SOF3 width multiplied by the number of interleaved scan components equals TIFF ImageWidth.
- CFARepeatPatternDim, CFAPattern and CFAPlaneColor are present and internally consistent.
- ActiveArea is valid (or defaults to the full raster when absent).

For the Redmi Note 14 Pro+ DNG structure observed so far, the mapping is 2040 × 3060 × 2 SOF3 samples per row -> 4080 × 3060 single-sample CFA raster. The components are interleaved in JPEG SOS scan order; they are not assumed to be RGB channels. The CFA pattern is then applied in stored raster coordinates, anchored at the ActiveArea top-left.

The inspector reports per-CFA-plane statistics over ActiveArea and retains the original sample values. It does not subtract black level, clamp values, apply orientation, demosaic, align frames or fuse them. An Orientation value outside the standard 1..8 range is reported and left untouched.

### On-device acceptance

1. Install the debug APK from the CFA reconstruction PR's successful GitHub Actions run.
2. Select the same four DNG files from the 2026-12-05 capture sequence.
3. Run **Analyze selected DNG frames** and save the report.
4. Confirm each file reports CFA raster reconstruction as SUCCESS with a 4080 × 3060 mosaic and the expected 2 × 2 pattern.
5. Confirm the CFA-plane counts are consistent across all four frames. For the full 4080 × 3060 active area and pattern [1, 0, 2, 1], the expected counts are 3,121,200 for plane 0, 6,242,400 for plane 1, and 3,121,200 for plane 2.

This validates raster placement, not demosaicing or multi-frame registration. A successful report must not be interpreted as proof that the camera physically shifts its sensor.
