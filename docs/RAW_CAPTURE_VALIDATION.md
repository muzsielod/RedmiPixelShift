# RAW/DNG capture, inspection and validation

This guide describes the current on-device DNG workflow. Earlier milestone notes in this file were consolidated because decoding, CFA reconstruction, demosaicing, color rendering and an experimental same-resolution fusion path have since been added.

## Capture a repeatable sequence

1. Install the debug APK from a successful Android CI run.
2. Open **Redmi Pixel Shift** and grant camera permission.
3. Choose a DNG save folder with sufficient free space.
4. Capture 4 RAW/DNG frames first; use 8 frames for a longer sequence.
5. Keep the phone and subject as still as practical, use stable lighting, and avoid moving subjects or flickering light.
6. Wait for the capture operation to finish and confirm the expected number of DNG files.
7. Save the capture report. Keep the source DNG files unchanged.

The app selects a rear camera advertising Camera2 RAW capability, chooses a supported RAW output size, and captures sequentially. A metering/baseline frame may be used before the requested saved sequence. Where device characteristics and request keys permit, exposure, focus, AWB and OIS settings are controlled or requested; inspect per-frame capture-result metadata rather than assuming a requested lock was honored.

Each RAW Image is paired with its TotalCaptureResult using the sensor timestamp before writing through Android DngCreator. DNG files are saved through the Storage Access Framework. The capture report includes relevant exposure, ISO, focus, frame-duration, AE/AWB, OIS and timestamp fields where available.

## Analyze selected DNG files

Use the app's DNG analysis action and Android document picker to select files from one sequence. Save the generated report. The supported inspection path validates TIFF/DNG structure and metadata, decodes supported lossless-JPEG SOF3 strips, reconstructs the supported CFA raster and reports CFA-plane statistics.

The decoder/reconstructor deliberately accepts only validated layouts. It does not infer a raster mapping merely because sample counts match. See [CFA raster reconstruction](CFA_RECONSTRUCTION.md).

## Render and export a DNG preview

For a supported DNG, use the app's RGB preview action. The renderer performs edge-aware Bayer demosaicing, applies the supported DNG color transform, estimates a preview exposure and encodes sRGB. Export the JPEG using the document picker.

This is a constrained DNG rendering path. It is not a full implementation of every DNG opcode, profile, crop, orientation and tone-rendering behavior. See [DNG color metadata](DNG_COLOR_METADATA.md) and [RGB preview](RGB_PREVIEW.md).

## Register and fuse DNG frames

The registration report estimates translation from a consistent green CFA phase and includes regional 3×3 diagnostics. The experimental DNG fusion prototype renders accepted frames independently, aligns them using translation-only bilinear resampling and averages them in linear light.

The output remains at the original rendered resolution. It may reduce random noise in suitable static scenes, but can soften detail or create ghosting. It is not true RAW-domain pixel-shift reconstruction and does not increase spatial resolution.

## JPEG 2× reconstruction is a separate pipeline

The JPEG workflow is the project's current super-resolution experiment. It uses multiple JPEG frames, registration with bounded local residuals, sub-pixel placement, sample rejection and linear-light fusion to produce a 2×-per-axis raster. It does not depend on the DNG fusion prototype. See the project [README](../README.md) and [status roadmap](PROJECT_STATUS.md).

## What to preserve when reporting a test

- Original source DNGs or JPEGs, unchanged.
- Device model and Android version.
- App commit/build identifier.
- Capture settings and per-frame metadata report.
- Registration/fusion diagnostic report.
- Exported result and exact output dimensions.
- Scene description and whether camera/subject motion was present.
- Processing time, if performance is being measured.

Do not treat successful CI, successful DNG parsing, a high correlation score or a larger output raster as proof of photographic quality. Compare results at native pixel scale against the source frames and appropriate baselines.
