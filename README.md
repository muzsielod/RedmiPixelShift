# Redmi Pixel Shift

An offline Android camera research project for multi-frame super-resolution on the Xiaomi Redmi Note 14 Pro+.

## Project goals

- Inspect the device's actual Camera2 capabilities before choosing a capture strategy.
- Capture repeatable, metadata-rich RAW/JPEG frame sequences where supported.
- Reconstruct higher-resolution images from real subpixel sampling; do not generate or hallucinate detail.
- Keep capture and processing on-device.
- Preserve source frames for debugging and reproducible comparisons.

## Current development stage

**Stage 1 — hardware capability probe.** The first app milestone reports camera IDs, hardware levels, sensor geometry, RAW/JPEG/YUV output sizes, high-resolution stream configuration, optical stabilization support, and relevant request capabilities.

No claim of true mechanical sensor-shift support is made. Android's standard OIS control stabilizes motion; it does not expose a command to move the sensor by a calibrated fraction of a pixel.

## Build

The GitHub Actions workflow builds the debug APK on pushes and pull requests. The project uses Gradle/Android Gradle Plugin and JDK 17.

## Device

Primary target: Xiaomi Redmi Note 14 Pro+ (Android 16).

## License

GPL-2.0-or-later.