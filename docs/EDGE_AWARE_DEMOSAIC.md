# Edge-aware Bayer demosaicing core

This stage adds a bounded row-streaming demosaicing algorithm. It reads the reconstructed CFA mosaic and emits linear camera-sample RGB rows through a callback. It does not allocate a full-resolution RGB frame and does not modify the source mosaic.

## Supported input

- 2×2 Bayer CFA
- Three color planes with one red, two green and one blue site per repeat cell
- Red and blue sites on opposite corners
- A valid reconstructed DngCfaReconstructor.Mosaic

Other CFA layouts are rejected explicitly.

## Interpolation

- At red and blue sites, green is reconstructed in horizontal and vertical directions. A local gradient comparison selects the lower-gradient direction; ties average both estimates.
- At green sites, the missing red or blue channel is interpolated along the axis where that color occurs in the CFA pattern, with a same-color correction term.
- The opposite chroma at red/blue sites is interpolated along the smoother of the two diagonal directions.
- Boundary coordinates are reflected so the CFA parity is retained.

The output remains in linear camera-sample units (double). It is not clamped or normalized. The caller must handle black level, white level, exposure, white balance, color matrices and display transfer functions as separate, explicit stages.

## Validation boundary

Synthetic tests cover constant-plane reconstruction, unsupported CFA rejection, row delivery and source-mosaic immutability. This is not yet a full DNG-to-RGB export path; the following integration stage will connect the row stream to a preview renderer without changing the underlying CFA samples.
