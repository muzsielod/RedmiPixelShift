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
