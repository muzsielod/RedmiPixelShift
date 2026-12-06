TestImageFolder — retained regression set

Purpose: reproducible A/B validation of PR #42 (row-local linear-light fusion).

Keep these eight original source frames unchanged:
- RedmiPixelShift_JPEG_20261206_115624_039_01.jpg
- RedmiPixelShift_JPEG_20261206_115624_039_02.jpg
- RedmiPixelShift_JPEG_20261206_115624_039_03.jpg
- RedmiPixelShift_JPEG_20261206_115624_039_04.jpg
- RedmiPixelShift_JPEG_20261206_115624_039_05.jpg
- RedmiPixelShift_JPEG_20261206_115624_039_06.jpg
- RedmiPixelShift_JPEG_20261206_115624_039_07.jpg
- RedmiPixelShift_JPEG_20261206_115624_039_08.jpg

Pre-PR #42 baseline:
- RedmiPixelShift-fused (5).jpg
- RedmiPixelShift-diagnostic-log (5).txt
- Total processing time: 76.403 s
- Mean of six reported fusion stages: 11.839 s

Post-PR #42 test:
- RedmiPixelShift-fused (6).jpg
- RedmiPixelShift-diagnostic-log (6).txt
- Total processing time: 88.406 s
- Five fusion stages ran between 11.294 and 11.477 s (mean 11.367 s), but frame 7 spiked to 26.115 s. Treat this as an outlier run; it does not establish an end-to-end speedup or regression.

The 60 s target is not yet met. For the next validation, reuse the same eight source frames and retain the newest fused JPEG with its matching diagnostic log. Keep the baseline pair until a later result supersedes it.
