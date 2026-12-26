# Edge-aware Bayer demosaicing

The app includes a row-streaming edge-aware Bayer demosaicer used by the DNG RGB preview renderer. It consumes the reconstructed CFA mosaic and emits RGB rows through a callback; it does not allocate a second full-resolution floating-point RGB image and does not modify the source mosaic.

## Supported input

- 2×2 Bayer CFA.
- Three color planes with one red, two green and one blue site per repeat cell.
- Red and blue sites on opposite corners.
- A valid reconstructed CFA mosaic with supported ActiveArea geometry.

Other CFA layouts are rejected explicitly.

## Interpolation

- At red and blue sites, green is reconstructed in horizontal and vertical directions. A local gradient comparison selects the lower-gradient direction; ties average both estimates.
- At green sites, the missing red or blue channel is interpolated along the axis where that color occurs in the CFA pattern, with a same-color correction term.
- The opposite chroma at red/blue sites is interpolated along the smoother of the two diagonal directions.
- Boundary coordinates are reflected so CFA parity is retained.

The demosaicer emits camera-sample RGB values in floating-point form. It does not itself perform black-level normalization, white balance, color-matrix conversion, exposure adjustment or display encoding. Those are handled by the DNG preview renderer.

## Integration and validation

The DNG RGB preview renderer consumes the row stream and applies the supported DNG color transform before sRGB encoding. The source CFA mosaic remains read-only.

Synthetic unit tests cover constant-plane reconstruction, unsupported CFA rejection, row delivery and source-mosaic immutability. These tests validate algorithmic invariants, not full photographic quality across all sensors and CFA patterns.
