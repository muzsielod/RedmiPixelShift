#!/usr/bin/env python3
"""Analyze full-resolution RedmiPixelShift JPEG test sets without modifying inputs."""
from pathlib import Path
import hashlib, json, zipfile, re
import cv2
import numpy as np

ROOT = Path("TestImageFolder")
OUT = Path("analysis-output")
OUT.mkdir(exist_ok=True)
ZIP = ROOT / "zipped file.zip"

def safe_extract(zf, destination):
    base = destination.resolve()
    for info in zf.infolist():
        target = (destination / info.filename).resolve()
        if target != base and base not in target.parents:
            raise RuntimeError(f"Unsafe ZIP member path: {info.filename}")
    zf.extractall(destination)

if ZIP.exists():
    with zipfile.ZipFile(ZIP) as z:
        safe_extract(z, ROOT / "zip-extracted")
        
def image_files():
    return sorted(p for p in ROOT.rglob("*") if p.is_file()
                  and p.suffix.lower() in (".jpg", ".jpeg")
                  and "analysis-output" not in p.parts)

files = image_files()
records = []
decoded = {}
for p in files:
    data = p.read_bytes()
    arr = np.frombuffer(data, np.uint8)
    im = cv2.imdecode(arr, cv2.IMREAD_COLOR)
    rec = {"file": str(p), "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest(),
           "decode_ok": im is not None}
    if im is not None:
        h, w = im.shape[:2]
        gray = cv2.cvtColor(im, cv2.COLOR_BGR2GRAY)
        lap = cv2.Laplacian(gray, cv2.CV_64F).var()
        gx = cv2.Sobel(gray, cv2.CV_32F, 1, 0, ksize=3)
        gy = cv2.Sobel(gray, cv2.CV_32F, 0, 1, ksize=3)
        rec.update(width=w, height=h, megapixels=round(w*h/1e6, 3),
                   laplacian_variance=round(float(lap), 3),
                   mean_luma=round(float(gray.mean()), 2),
                   std_luma=round(float(gray.std()), 2),
                   gradient_energy=round(float(np.mean(gx*gx+gy*gy)), 3))
        decoded[p] = im
    records.append(rec)

sources = [(p, im) for p, im in decoded.items()
           if re.search(r"_\d{2}\.jpe?g$", p.name, re.I)]
fused = [(p, im) for p, im in decoded.items()
         if "fused" in p.stem.lower()]

lines = ["# RedmiPixelShift full-resolution image analysis", "",
         f"Images decoded: {len(decoded)} / {len(files)}",
         f"Source frames: {len(sources)}", f"Fused outputs: {len(fused)}", "",
         "## File inventory"]
for r in records:
    lines.append(f"- {r['file']}: {r.get('width','?')}x{r.get('height','?')}, "
                 f"{r['bytes']} bytes, Laplacian={r.get('laplacian_variance','n/a')}, "
                 f"mean luma={r.get('mean_luma','n/a')}")
if sources:
    refp, ref = max(sources, key=lambda x: cv2.Laplacian(
        cv2.cvtColor(x[1], cv2.COLOR_BGR2GRAY), cv2.CV_64F).var())
    rh, rw = ref.shape[:2]
    lines += ["", "## Source-frame registration", f"Sharpness reference: {refp.name}"]
    refg = cv2.cvtColor(ref, cv2.COLOR_BGR2GRAY)
    orb = cv2.ORB_create(nfeatures=12000, scaleFactor=1.2, nlevels=8)
    kp1, des1 = orb.detectAndCompute(refg, None)
    for p, im in sources:
        if p == refp:
            continue
        gray = cv2.cvtColor(im, cv2.COLOR_BGR2GRAY)
        kp2, des2 = orb.detectAndCompute(gray, None)
        if des1 is None or des2 is None:
            lines.append(f"- {p.name}: insufficient ORB features")
            continue
        matcher = cv2.BFMatcher(cv2.NORM_HAMMING)
        pairs = matcher.knnMatch(des1, des2, k=2)
        good = [m for m,n in pairs if m.distance < 0.75*n.distance]
        if len(good) < 8:
            lines.append(f"- {p.name}: only {len(good)} good feature matches")
            continue
        a = np.float32([kp1[m.queryIdx].pt for m in good])
        b = np.float32([kp2[m.trainIdx].pt for m in good])
        M, inliers = cv2.estimateAffinePartial2D(b, a, method=cv2.RANSAC,
                                                  ransacReprojThreshold=2.0,
                                                  maxIters=3000, confidence=0.995)
        if M is None:
            lines.append(f"- {p.name}: affine registration failed ({len(good)} matches)")
            continue
        count = int(inliers.sum()) if inliers is not None else 0
        angle = float(np.degrees(np.arctan2(M[1,0], M[0,0])))
        scale = float(np.hypot(M[0,0], M[1,0]))
        lines.append(f"- {p.name}: matches={len(good)}, inliers={count}, "
                     f"translation=({M[0,2]:.2f},{M[1,2]:.2f}) px, "
                     f"rotation={angle:.4f} deg, scale={scale:.6f}")
if fused and sources:
    refp, ref = max(sources, key=lambda x: cv2.Laplacian(
        cv2.cvtColor(x[1], cv2.COLOR_BGR2GRAY), cv2.CV_64F).var())
    rh, rw = ref.shape[:2]
    base = cv2.resize(ref, (rw*2, rh*2), interpolation=cv2.INTER_CUBIC)
    lines += ["", "## Fused output versus 2x enlargement baseline",
              "Metrics are descriptive, not proof of resolved optical detail."]
    for p, im in fused:
        h,w = im.shape[:2]
        if (w,h) != (rw*2,rh*2):
            lines.append(f"- {p.name}: size {w}x{h}; expected {rw*2}x{rh*2}; direct comparison skipped")
            continue
        fgray = cv2.cvtColor(im, cv2.COLOR_BGR2GRAY)
        bgray = cv2.cvtColor(base, cv2.COLOR_BGR2GRAY)
        # Compare gradient energy and edge energy at equal output dimensions.
        def metrics(g):
            gx=cv2.Sobel(g,cv2.CV_32F,1,0,ksize=3)
            gy=cv2.Sobel(g,cv2.CV_32F,0,1,ksize=3)
            return float(np.mean(gx*gx+gy*gy)), float(cv2.Laplacian(g,cv2.CV_64F).var())
        fe,fl=metrics(fgray); be,bl=metrics(bgray)
        lines.append(f"- {p.name}: {w}x{h}; gradient energy={fe:.3f} "
                     f"(bicubic baseline {be:.3f}, ratio {fe/max(be,1e-9):.3f}); "
                     f"Laplacian variance={fl:.3f} (baseline {bl:.3f}, ratio {fl/max(bl,1e-9):.3f})")

# Export visual-review images so the analysis artifact includes both metrics and
# image-level evidence. A center crop is kept at native 2x output pixel scale.
if fused and sources:
    review = OUT / "visual-review"
    review.mkdir(parents=True, exist_ok=True)

    def version_number(item):
        match = re.search(r"\\((\\d+)\\)$", item[0].stem)
        return int(match.group(1)) if match else 0

    latest_path, latest_image = max(fused, key=version_number)
    latest_h, latest_w = latest_image.shape[:2]
    preview_width = 1600
    preview_height = max(1, round(latest_h * preview_width / latest_w))
    preview = cv2.resize(latest_image, (preview_width, preview_height),
                         interpolation=cv2.INTER_AREA)
    cv2.imwrite(str(review / "latest-full-preview.jpg"), preview,
                [cv2.IMWRITE_JPEG_QUALITY, 90])

    if (latest_w, latest_h) == (rw * 2, rh * 2):
        crop_size = min(640, rw // 3, rh // 3)
        x0 = max(0, min(rw - crop_size, rw // 2 - crop_size // 2))
        y0 = max(0, min(rh - crop_size, rh // 2 - crop_size // 2))
        x1, y1 = x0 + crop_size, y0 + crop_size
        base_crop = base[y0*2:y1*2, x0*2:x1*2]

        by_stem = {p.stem.lower(): (p, im) for p, im in fused}
        candidates = [
            ("Bicubic enlargement baseline", base_crop),
            ("Earlier fused output", by_stem.get("redmipixelshift-fused", (None, None))[1]),
            ("Previous corrupted output", by_stem.get("redmipixelshift-fused (3)", (None, None))[1]),
            ("Latest fused output", latest_image),
        ]
        tiles = []
        for label, candidate in candidates:
            if candidate is None:
                continue
            if candidate.shape[:2] == (rh, rw):
                candidate = cv2.resize(candidate, (rw*2, rh*2),
                                       interpolation=cv2.INTER_CUBIC)
            crop = (candidate[y0*2:y1*2, x0*2:x1*2]
                    if candidate.shape[:2] == (rh*2, rw*2) else candidate)
            if crop.shape[:2] != (crop_size*2, crop_size*2):
                continue
            header = np.full((52, crop_size*2, 3), 28, dtype=np.uint8)
            cv2.putText(header, label, (18, 35), cv2.FONT_HERSHEY_SIMPLEX,
                        0.85, (245, 245, 245), 2, cv2.LINE_AA)
            tiles.append(np.vstack([header, crop]))
        if tiles:
            while len(tiles) < 4:
                tiles.append(np.full_like(tiles[0], 24))
            top = np.hstack(tiles[:2])
            bottom = np.hstack(tiles[2:4])
            cv2.imwrite(str(review / "comparison-center-1to1.jpg"),
                        np.vstack([top, bottom]),
                        [cv2.IMWRITE_JPEG_QUALITY, 94])
        lines += ["", "## Visual review artifacts",
                  f"- Latest output: {latest_path.name}",
                  "- visual-review/latest-full-preview.jpg: full-frame preview",
                  "- visual-review/comparison-center-1to1.jpg: matched center crop at native output pixel scale"]
report = "\n".join(lines) + "\n"
(OUT/"analysis-report.md").write_text(report, encoding="utf-8")
(OUT/"inventory.json").write_text(json.dumps(records, indent=2), encoding="utf-8")
print(report)
