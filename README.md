# Redmi Pixel Shift

An offline Android computational-photography research app for testing multi-frame reconstruction on the Xiaomi Redmi Note 14 Pro+.

The project investigates whether small, naturally occurring camera movements between consecutive captures can provide useful sub-pixel sampling diversity. It does **not** control a mechanical sensor-shift mechanism, and a 2× output raster must not be confused with a guaranteed 4× increase in resolved detail.

## Current status

The repository contains two distinct experimental processing paths:

| Pipeline | Current implementation | What it produces | Main limitation |
|---|---|---|---|
| Multi-frame JPEG | Implemented 2× reconstruction path (Android/JNI) | A 2×-width × 2×-height fused image | Detail gain depends on real sub-pixel diversity, lens/JPEG quality, motion and registration accuracy |
| Multi-frame DNG | Same-resolution fusion prototype | Original-resolution RGB image from accepted DNG frames | Translation-only alignment; not a CFA-domain or super-resolution reconstruction |
| Single-frame DNG | Decode, CFA reconstruction, edge-aware demosaic and DNG-matrix RGB rendering | Full-resolution color-managed preview/export | Conservative supported-tag/layout policy; not a complete Adobe Camera Raw rendering pipeline |
| DNG registration | Green-CFA-phase translation estimate plus 3×3 regional diagnostics | Registration report and candidate offsets | Limited motion model; some estimates are consumed by the RAW fusion prototype, but remain experimental |

### JPEG reconstruction

The JPEG path selects a sharp reference frame, estimates global affine alignment with bounded local residual motion, rejects some inconsistent samples, and places sub-pixel samples into a 2× output grid. Fusion is performed in linear-light with edge-aware weighting. The implementation uses native C++/JNI for the processing engine.

A retained eight-frame test sequence currently demonstrates a 6120 × 8160 (49.94 MP) output. Its diagnostic log reports seven of eight frames combined and all four half-pixel phase bins observed. This is a useful test result, not a universal quality guarantee. See [the test-image notes](TestImageFolder/Readme.txt).

### DNG pipeline

The DNG path conservatively decodes supported lossless-JPEG SOF3 data, reconstructs the CFA raster for the validated row-interleaved layout, and performs edge-aware Bayer demosaicing. The RGB preview renderer uses DNG AnalogBalance, CameraCalibration, ColorMatrix/ForwardMatrix data and dual-illuminant interpolation to build a camera-to-linear-sRGB transform, followed by preview exposure and sRGB encoding.

The DNG multi-frame prototype estimates translations from a consistent green CFA phase, renders frames independently, aligns them with bilinear sampling and averages in linear light. It operates at the original output dimensions. It is not yet a full raw-domain reconstruction and cannot recover additional spatial resolution.

## Device and platform

- Primary device: Xiaomi Redmi Note 14 Pro+.
- Android application; minimum SDK 29, target/compile SDK 36.
- Java 17 source compatibility.
- Android Camera2 RAW capture and Storage Access Framework file selection/export.
- Processing is designed to run locally on the device; captured images are not uploaded by the app.

Device-specific behavior must be validated on the target phone. Camera2 capability reporting does not guarantee that every manual capture control is available or honored.

## Build and automated checks

The [Android CI workflow](.github/workflows/android.yml) runs unit tests and builds a debug APK using JDK 17, Gradle 8.13 and Android SDK 36. The [full-resolution image-analysis workflow](.github/workflows/full-resolution-image-analysis.yml) analyzes the retained test images and publishes an artifact/report.

For local builds, use a compatible JDK 17 installation and Android SDK platform/build tools 36:

```bash
gradle --no-daemon :app:testDebugUnitTest
gradle --no-daemon :app:assembleDebug
```

The full-resolution analysis can be run with Python 3.11 and the dependencies declared by the workflow (NumPy and OpenCV headless):

```bash
python tools/analyze_test_images.py
```

## Documentation

- [Development roadmap and feature status](docs/PROJECT_STATUS.md)
- [RAW/DNG capture and validation](docs/RAW_CAPTURE_VALIDATION.md)
- [CFA raster reconstruction](docs/CFA_RECONSTRUCTION.md)
- [DNG color metadata and rendering](docs/DNG_COLOR_METADATA.md)
- [Edge-aware demosaicing](docs/EDGE_AWARE_DEMOSAIC.md)
- [DNG multi-frame registration](docs/MULTIFRAME_REGISTRATION.md)
- [DNG RGB preview/export](docs/RGB_PREVIEW.md)
- [Retained test-image set and measured result](TestImageFolder/Readme.txt)

## Important terminology

- **Sensor shift:** physical, controlled movement of the image sensor. This project does not claim to implement or command it.
- **Sub-pixel sampling:** different captures observe scene detail at slightly different positions. This can support computational super-resolution when alignment and sampling diversity are sufficient.
- **2× output dimensions:** twice the width and height (four times as many output pixels); it does not prove four times the resolved detail.
- **RAW/DNG fusion prototype:** same-resolution RGB stacking after DNG rendering, not true CFA-domain pixel-shift reconstruction.

## License

GPL-2.0-or-later. See [LICENSE](LICENSE).
