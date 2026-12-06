package io.github.muzsielod.redmipixelshift;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.content.Intent;
import android.content.ClipData;
import android.database.Cursor;
import android.provider.OpenableColumns;
import android.net.Uri;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.os.Build;
import android.os.Bundle;
import android.util.Range;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.OutputStream;
import java.io.InputStream;
import java.io.IOException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public final class MainActivity extends Activity {
    private static final int CAMERA_PERMISSION_REQUEST = 41;
    private static final int SAVE_REPORT_REQUEST = 42;
    private static final int SELECT_DNG_FOLDER_REQUEST = 43;
    private static final int SELECT_DNG_FILES_REQUEST = 44;
    private static final int SELECT_PREVIEW_DNG_REQUEST = 45;
    private static final int SAVE_PREVIEW_REQUEST = 46;
    private static final int SELECT_JPEG_FILES_REQUEST = 47;
    private TextView reportView;
    private ImageView previewView;
    private Button savePreviewButton;
    private Bitmap latestPreview;
    private boolean previewInProgress;
    private TextView captureStatus;
    private String latestReport = "";
    private Uri dngFolderUri;
    private RawDngCapture rawCapture;
    private JpegBurstCapture jpegCapture;
    private int pendingJpegFrameCount;
    private int pendingFrameCount;
    private boolean fusionSelection;
    private boolean latestPreviewIsFusion;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        CrashLog.install(this);
        buildUi();
        String savedFolder = getPreferences(MODE_PRIVATE).getString("dng_folder_uri", null);
        if (savedFolder != null) dngFolderUri = Uri.parse(savedFolder);
        String captureFolder = getIntent().getStringExtra("capture_folder_uri");
        if (captureFolder != null && !captureFolder.isEmpty()) {
            DiagnosticsStore.readReport(this);
        }
        captureStatus.setText(dngFolderUri == null ? "DNG folder: not selected" : "DNG folder: selected");
        String savedDiagnostics = DiagnosticsStore.readReport(this);
        if (savedDiagnostics.isEmpty()) {
            reportView.setText("Ready. Capture a JPEG burst for fast 2× reconstruction, or use the RAW/DNG path.");
        } else {
            latestReport = savedDiagnostics;
            reportView.setText(latestReport);
            captureStatus.setText("Latest camera reconstruction diagnostics loaded.");
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_PERMISSION_REQUEST);
        }
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(20), dp(18), dp(16));
        root.setBackgroundColor(Color.rgb(17, 19, 23));

        TextView title = new TextView(this);
        title.setText("REDMI PIXEL SHIFT");
        title.setTextColor(Color.WHITE);
        title.setTextSize(21);
        title.setLetterSpacing(0.08f);
        title.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(title, new LinearLayout.LayoutParams(-1, dp(44)));

        TextView subtitle = new TextView(this);
        subtitle.setText("Multi-frame RAW fusion prototype");
        subtitle.setTextColor(Color.rgb(155, 165, 180));
        subtitle.setTextSize(13);
        root.addView(subtitle, new LinearLayout.LayoutParams(-1, dp(30)));

        Button runAnalyzer = new Button(this);
        runAnalyzer.setText("Run camera analyzer");
        runAnalyzer.setOnClickListener(v -> refreshReport());
        root.addView(runAnalyzer, new LinearLayout.LayoutParams(-1, dp(44)));

        Button latestBurst = new Button(this);
        latestBurst.setText("Analyze latest camera JPEG burst");
        latestBurst.setOnClickListener(v -> analyzeLatestCameraBurst());
        root.addView(latestBurst, new LinearLayout.LayoutParams(-1, dp(44)));

        Button analyzeDng = new Button(this);
        analyzeDng.setText("Analyze selected DNG frames");
        analyzeDng.setOnClickListener(v -> {
            fusionSelection = false;
            chooseDngFiles();
        });
        root.addView(analyzeDng, new LinearLayout.LayoutParams(-1, dp(44)));

        Button saveLog = new Button(this);
        saveLog.setText("Save diagnostic log to file");
        saveLog.setOnClickListener(v -> saveReport());
        root.addView(saveLog, new LinearLayout.LayoutParams(-1, dp(44)));

        Button chooseFolder = new Button(this);
        chooseFolder.setText("Choose capture save folder");
        chooseFolder.setOnClickListener(v -> chooseDngFolder());
        root.addView(chooseFolder, new LinearLayout.LayoutParams(-1, dp(48)));

        Button captureFour = new Button(this);
        captureFour.setText("Capture 4 RAW / DNG frames");
        captureFour.setOnClickListener(v -> startDngCapture(4));
        root.addView(captureFour, new LinearLayout.LayoutParams(-1, dp(48)));

        Button captureEight = new Button(this);
        captureEight.setText("Capture 8 RAW / DNG frames");
        captureEight.setOnClickListener(v -> startDngCapture(8));
        root.addView(captureEight, new LinearLayout.LayoutParams(-1, dp(48)));

        Button captureJpegFour = new Button(this);
        captureJpegFour.setText("Capture 4 JPEG frames (fast)");
        captureJpegFour.setOnClickListener(v -> startJpegCapture(4));
        root.addView(captureJpegFour, new LinearLayout.LayoutParams(-1, dp(48)));

        Button captureJpegEight = new Button(this);
        captureJpegEight.setText("Capture 8 JPEG frames (fast)");
        captureJpegEight.setOnClickListener(v -> startJpegCapture(8));
        root.addView(captureJpegEight, new LinearLayout.LayoutParams(-1, dp(48)));

        Button fuseFrames = new Button(this);
        fuseFrames.setText("Create fused image from selected DNGs");
        fuseFrames.setOnClickListener(v -> {
            fusionSelection = true;
            chooseDngFiles();
        });
        root.addView(fuseFrames, new LinearLayout.LayoutParams(-1, dp(48)));

        Button superResolution = new Button(this);
        superResolution.setText("Reconstruct 2× from selected JPEG frames");
        superResolution.setOnClickListener(v -> chooseJpegFiles());
        root.addView(superResolution, new LinearLayout.LayoutParams(-1, dp(48)));

        savePreviewButton = new Button(this);
        savePreviewButton.setText("Save fused JPEG");
        savePreviewButton.setEnabled(false);
        savePreviewButton.setOnClickListener(v -> saveRgbPreview());
        root.addView(savePreviewButton, new LinearLayout.LayoutParams(-1, dp(48)));

        captureStatus = new TextView(this);
        captureStatus.setTextColor(Color.rgb(155, 210, 170));
        captureStatus.setTextSize(12);
        captureStatus.setPadding(dp(4), dp(8), dp(4), dp(8));
        captureStatus.setText(dngFolderUri == null ? "DNG folder: not selected" : "DNG folder: selected");
        root.addView(captureStatus, new LinearLayout.LayoutParams(-1, -2));

        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        previewView = new ImageView(this);
        previewView.setAdjustViewBounds(true);
        previewView.setMaxHeight(dp(360));
        previewView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        previewView.setVisibility(View.GONE);
        content.addView(previewView, new LinearLayout.LayoutParams(-1, -2));
        reportView = new TextView(this);
        reportView.setTextColor(Color.rgb(220, 225, 232));
        reportView.setTextSize(12.5f);
        reportView.setTypeface(android.graphics.Typeface.MONOSPACE);
        reportView.setPadding(dp(4), dp(14), dp(4), dp(24));
        reportView.setText("Ready for RAW capture.");
        content.addView(reportView, new LinearLayout.LayoutParams(-1, -2));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == CAMERA_PERMISSION_REQUEST && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            if (pendingJpegFrameCount > 0) {
                int count = pendingJpegFrameCount; pendingJpegFrameCount = 0; startJpegCapture(count);
            } else if (pendingFrameCount > 0) {
                int count = pendingFrameCount; pendingFrameCount = 0; startDngCapture(count);
            }
        } else if (requestCode == CAMERA_PERMISSION_REQUEST) {
            reportView.setText("Camera permission denied. Grant it in Android Settings to inspect camera capabilities.");
        }
    }

    private void refreshReport() {
        try {
            StringBuilder report = new StringBuilder();
            if (latestReport != null && !latestReport.trim().isEmpty()) {
                report.append(latestReport).append("\n\n");
            }
            report.append("CAMERA CAPABILITY ANALYSIS\n").append(buildReport());
            String previousCrash = CrashLog.read(this);
            if (!previousCrash.isEmpty()) {
                report.append("\n\nPREVIOUS APP CRASH (captured automatically)\n").append(previousCrash);
            }
            latestReport = report.toString();
            reportView.setText(latestReport);
            captureStatus.setText("Camera analyzer completed.");
        } catch (Exception e) {
            String failure = "CAMERA ANALYZER FAILED\n\n" + e.getClass().getSimpleName() + ": " + e.getMessage();
            latestReport = (latestReport == null || latestReport.isEmpty()) ? failure : latestReport + "\n\n" + failure;
            reportView.setText(latestReport);
            captureStatus.setText("Camera analyzer failed.");
        }
    }

    private void saveReport() {
        if (latestReport == null || latestReport.isEmpty()) {
            Toast.makeText(this, "No report is available yet. Refresh the report first.", Toast.LENGTH_SHORT).show();
            return;
        }
        DiagnosticsStore.saveReport(this, latestReport);
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TITLE, "RedmiPixelShift-diagnostic-log.txt");
        try {
            startActivityForResult(intent, SAVE_REPORT_REQUEST);
        } catch (Exception e) {
            Toast.makeText(this, "Could not open the save dialog: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void chooseDngFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, SELECT_DNG_FOLDER_REQUEST);
    }

    private void chooseDngFiles() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, SELECT_DNG_FILES_REQUEST);
        } catch (Exception e) {
            Toast.makeText(this, "Could not open the DNG picker: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void choosePreviewDng() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, SELECT_PREVIEW_DNG_REQUEST);
        } catch (Exception e) {
            Toast.makeText(this, "Could not open the DNG picker: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void chooseJpegFiles() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { startActivityForResult(intent, SELECT_JPEG_FILES_REQUEST); }
        catch (Exception e) { Toast.makeText(this, "Could not open JPEG picker: " + e.getMessage(), Toast.LENGTH_LONG).show(); }
    }

    private void saveRgbPreview() {
        if (latestPreview == null || latestPreview.isRecycled()) {
            Toast.makeText(this, "Generate an RGB preview first.", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/jpeg");
        intent.putExtra(Intent.EXTRA_TITLE, latestPreviewIsFusion ? "RedmiPixelShift-fused.jpg" : "RedmiPixelShift-RGB-preview.jpg");
        try {
            startActivityForResult(intent, SAVE_PREVIEW_REQUEST);
        } catch (Exception e) {
            Toast.makeText(this, "Could not open the image save dialog: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void generateRgbPreview(Uri uri) {
        if (previewInProgress) {
            Toast.makeText(this, "An RGB preview is already being generated.", Toast.LENGTH_SHORT).show();
            return;
        }
        previewInProgress = true;
        captureStatus.setText("Decoding DNG and rendering RGB preview…");
        new Thread(() -> {
            Bitmap bitmap = null;
            try {
                String name = queryDisplayName(uri);
                DngMetadataInspector.Analysis analysis;
                try (InputStream input = getContentResolver().openInputStream(uri)) {
                    if (input == null) throw new IOException("Content provider returned no input stream.");
                    analysis = DngMetadataInspector.analyze(input, name);
                }
                bitmap = DngRgbPreviewRenderer.render(analysis);
                Bitmap completed = bitmap;
                String report = analysis.report
                        + "\nRGB PREVIEW: " + completed.getWidth() + "x" + completed.getHeight()
                        + " DNG color-managed RGB.\n"
                        + "DNG dual-illuminant ForwardMatrix -> XYZ D50 -> linear sRGB; "
                        + "global 99.5th-percentile exposure target=0.35 linear; sRGB transfer applied.\n"
                        + "Black-level subtraction and edge-aware demosaicing applied. "
                        + "Original CFA samples remain unchanged.\n";
                runOnUiThread(() -> {
                    Bitmap previous = latestPreview;
                    latestPreview = completed;
                    previewView.setImageBitmap(completed);
                    previewView.setVisibility(View.VISIBLE);
                    savePreviewButton.setEnabled(true);
                    latestPreviewIsFusion = false;
                    savePreviewButton.setText("Save RGB preview (.jpg)");
                    latestReport = report;
                    DiagnosticsStore.saveReport(MainActivity.this, latestReport);
                    reportView.setText(report);
                    previewInProgress = false;
                    captureStatus.setText("RGB preview generated — " + completed.getWidth() + "x" + completed.getHeight() + ".");
                    if (previous != null && previous != completed && !previous.isRecycled()) previous.recycle();
                    Toast.makeText(MainActivity.this, "RGB preview generated.", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
                runOnUiThread(() -> {
                    previewInProgress = false;
                    captureStatus.setText("RGB preview failed: " + e.getMessage());
                    Toast.makeText(MainActivity.this, "RGB preview failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }, "DngRgbPreview").start();
    }

    private void analyzeDngFiles(Intent data) {
        List<Uri> selected = new ArrayList<>();
        if (data.getClipData() != null) {
            ClipData clip = data.getClipData();
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri uri = clip.getItemAt(i).getUri();
                if (uri != null) selected.add(uri);
            }
        } else if (data.getData() != null) {
            selected.add(data.getData());
        }
        if (selected.isEmpty()) {
            captureStatus.setText("No DNG files selected.");
            return;
        }
        if (selected.size() > 16) {
            Toast.makeText(this, "Select up to 16 DNG files per analysis.", Toast.LENGTH_LONG).show();
            return;
        }
        final List<Uri> files = new ArrayList<>(selected);
        if (fusionSelection) {
            fusionSelection = false;
            if (files.size() < 2 || files.size() > 8) {
                captureStatus.setText("Fusion requires 2 to 8 DNG frames.");
                Toast.makeText(this, "Select 2 to 8 DNG frames.", Toast.LENGTH_LONG).show();
                return;
            }
            generateFusion(files);
            return;
        }
        captureStatus.setText("Inspecting and registering " + files.size() + " DNG file(s)…");
        new Thread(() -> {
            StringBuilder result = new StringBuilder("DNG METADATA ANALYSIS\n");
            result.append("Selected files: ").append(files.size()).append("\n");
            List<DngCfaReconstructor.Mosaic> mosaics = new ArrayList<>();
            int failed = 0;
            for (int i = 0; i < files.size(); i++) {
                Uri uri = files.get(i);
                try {
                    String name = queryDisplayName(uri);
                    DngMetadataInspector.Analysis frameAnalysis;
                    try (InputStream input = getContentResolver().openInputStream(uri)) {
                        if (input == null) throw new IOException("Content provider returned no input stream.");
                        frameAnalysis = DngMetadataInspector.analyze(input, name);
                    }
                    result.append("\n--- FILE ").append(i + 1).append(" ---\n");
                    result.append(frameAnalysis.report);
                    if (frameAnalysis.mosaic == null) {
                        failed++;
                        result.append("REGISTRATION INPUT: unavailable — no validated CFA mosaic.\n");
                    } else {
                        mosaics.add(frameAnalysis.mosaic);
                    }
                } catch (Exception e) {
                    failed++;
                    result.append("\n--- FILE ").append(i + 1).append(" ---\n");
                    result.append("INSPECTION FAILED: ").append(e.getClass().getSimpleName())
                            .append(": ").append(e.getMessage()).append("\n");
                }
            }
            result.append("\nREGISTRATION INPUT SUMMARY: ").append(mosaics.size())
                    .append(" usable CFA mosaic(s), ").append(failed).append(" failed/unavailable file(s).\n");
            if (mosaics.size() >= 2 && failed == 0) {
                try {
                    result.append("\n").append(DngFrameRegistration.analyze(mosaics).report());
                } catch (Exception e) {
                    result.append("\nMULTI-FRAME REGISTRATION: NOT COMPLETED — ")
                            .append(e.getClass().getSimpleName()).append(": ")
                            .append(e.getMessage()).append("\n");
                }
            } else {
                result.append("MULTI-FRAME REGISTRATION: NOT RUN — select at least two valid, compatible DNG frames.\n");
            }
            String analysis = result.toString();
            runOnUiThread(() -> {
                latestReport = latestReport + "\n\n" + analysis;
                DiagnosticsStore.saveReport(MainActivity.this, latestReport);
                reportView.setText(latestReport);
                captureStatus.setText("DNG metadata and registration analysis complete — " + files.size() + " file(s).");
                Toast.makeText(MainActivity.this, "DNG registration analysis complete.", Toast.LENGTH_SHORT).show();
            });
        }, "DngMetadataInspector").start();
    }

    private void generateFusion(List<Uri> files) {
        if (previewInProgress) {
            Toast.makeText(this, "Image processing is already running.", Toast.LENGTH_SHORT).show();
            return;
        }
        previewInProgress = true;
        captureStatus.setText("Decoding and fusing " + files.size() + " RAW frames…");
        new Thread(() -> {
            DngMultiFrameFusion.Result fusion = null;
            try {
                List<DngMetadataInspector.Analysis> analyses = new ArrayList<>();
                StringBuilder names = new StringBuilder();
                for (int i = 0; i < files.size(); i++) {
                    Uri uri = files.get(i);
                    String name = queryDisplayName(uri);
                    try (InputStream input = getContentResolver().openInputStream(uri)) {
                        if (input == null) throw new IOException("Could not open " + name);
                        analyses.add(DngMetadataInspector.analyze(input, name));
                    }
                    if (i > 0) names.append(", ");
                    names.append(name);
                }
                fusion = DngMultiFrameFusion.fuse(analyses);
                Bitmap completed = fusion.bitmap;
                String report = fusion.report + "\nInput files: " + names + "\n";
                DngMultiFrameFusion.Result completedFusion = fusion;
                runOnUiThread(() -> {
                    Bitmap previous = latestPreview;
                    latestPreview = completed;
                    latestPreviewIsFusion = true;
                    previewView.setImageBitmap(completed);
                    previewView.setVisibility(View.VISIBLE);
                    savePreviewButton.setEnabled(true);
                    savePreviewButton.setText("Save fused JPEG");
                    latestReport = report;
                    reportView.setText(report);
                    previewInProgress = false;
                    captureStatus.setText("Fusion complete — " + completedFusion.fusedFrames + " frames combined.");
                    if (previous != null && previous != completed && !previous.isRecycled()) previous.recycle();
                    Toast.makeText(MainActivity.this, "Fused image created.", Toast.LENGTH_LONG).show();
                });
            } catch (Exception e) {
                if (fusion != null && fusion.bitmap != null && !fusion.bitmap.isRecycled()) fusion.bitmap.recycle();
                runOnUiThread(() -> {
                    previewInProgress = false;
                    captureStatus.setText("Fusion failed: " + e.getMessage());
                    latestReport = "FUSION FAILED\n" + e.getClass().getSimpleName() + ": " + e.getMessage();
                    DiagnosticsStore.saveReport(MainActivity.this, latestReport);
                    reportView.setText(latestReport);
                    Toast.makeText(MainActivity.this, "Fusion failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }, "DngMultiFrameFusion").start();
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) return cursor.getString(index);
            }
        } catch (Exception ignored) {}
        return uri.getLastPathSegment() == null ? "selected.dng" : uri.getLastPathSegment();
    }

    private void processJpegFiles(Intent data) {
        List<Uri> files = new ArrayList<>();
        if (data.getClipData() != null) {
            ClipData clip = data.getClipData();
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri uri = clip.getItemAt(i).getUri();
                if (uri != null) files.add(uri);
            }
        } else if (data.getData() != null) {
            files.add(data.getData());
        }
        processJpegUris(files, "Manually selected JPEG frames");
    }

    private void analyzeLatestCameraBurst() {
        Uri folder = DiagnosticsStore.readCaptureFolder(this);
        List<String> names = DiagnosticsStore.readCaptureNames(this);
        if (folder == null || names.size() < 2) {
            Toast.makeText(this, "No recent camera burst is available. Capture a new burst first.", Toast.LENGTH_LONG).show();
            return;
        }
        captureStatus.setText("Finding the latest captured JPEG frames…");
        new Thread(() -> {
            try {
                List<Uri> files = findCapturedUris(folder, names);
                if (files.size() != names.size()) {
                    throw new IOException("Found " + files.size() + " of " + names.size()
                            + " original frames in the saved capture folder.");
                }
                runOnUiThread(() -> processJpegUris(files, "Latest camera capture burst"));
            } catch (Exception e) {
                String failure = "LATEST CAMERA BURST ANALYSIS FAILED\n"
                        + e.getClass().getSimpleName() + ": " + e.getMessage();
                runOnUiThread(() -> {
                    latestReport = failure;
                    DiagnosticsStore.saveReport(MainActivity.this, latestReport);
                    reportView.setText(latestReport);
                    captureStatus.setText("Could not load the latest camera burst.");
                    Toast.makeText(MainActivity.this, e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }, "FindLatestPixelShiftBurst").start();
    }

    private List<Uri> findCapturedUris(Uri folder, List<String> names) throws Exception {
        java.util.Map<String, Uri> found = new java.util.HashMap<>();
        String treeId = DocumentsContract.getTreeDocumentId(folder);
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, treeId);
        String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME};
        try (Cursor cursor = getContentResolver().query(children, columns, null, null, null)) {
            if (cursor == null) throw new IOException("Could not list the saved camera folder.");
            int idColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
            int nameColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            while (cursor.moveToNext()) {
                String name = cursor.getString(nameColumn);
                if (names.contains(name)) {
                    String documentId = cursor.getString(idColumn);
                    found.put(name, DocumentsContract.buildDocumentUriUsingTree(folder, documentId));
                }
            }
        }
        List<Uri> ordered = new ArrayList<>();
        for (String name : names) {
            Uri uri = found.get(name);
            if (uri != null) ordered.add(uri);
        }
        return ordered;
    }

    private void processJpegUris(List<Uri> files, String sourceDescription) {
        if (files == null || files.size() < 2 || files.size() > 8) {
            captureStatus.setText("Select between 2 and 8 JPEG frames.");
            Toast.makeText(this, "Select 2 to 8 JPEG frames.", Toast.LENGTH_LONG).show();
            return;
        }
        final List<Uri> selected = new ArrayList<>(files);
        if (previewInProgress) {
            Toast.makeText(this, "Image processing is already running.", Toast.LENGTH_SHORT).show();
            return;
        }
        previewInProgress = true;
        captureStatus.setText("Registering JPEG frames and reconstructing 2× output…");
        new Thread(() -> {
            JpegSuperResolution.Result result = null;
            try {
                result = JpegSuperResolution.process(selected, getContentResolver());
                Bitmap completed = result.bitmap;
                StringBuilder reportBuilder = new StringBuilder(result.report);
                reportBuilder.append("\nSource: ").append(sourceDescription).append("\nInput files:\n");
                for (Uri uri : selected) reportBuilder.append(" - ").append(queryDisplayName(uri)).append("\n");
                String report = reportBuilder.toString();
                runOnUiThread(() -> {
                    Bitmap previous = latestPreview;
                    latestPreview = completed;
                    latestPreviewIsFusion = true;
                    previewView.setImageBitmap(completed);
                    previewView.setVisibility(View.VISIBLE);
                    savePreviewButton.setEnabled(true);
                    savePreviewButton.setText("Save 2× reconstructed JPEG");
                    latestReport = report;
                    DiagnosticsStore.saveReport(MainActivity.this, latestReport);
                    reportView.setText(report);
                    previewInProgress = false;
                    captureStatus.setText("2× reconstruction complete — " + completed.getWidth() + "×" + completed.getHeight() + ".");
                    if (previous != null && previous != completed && !previous.isRecycled()) previous.recycle();
                    Toast.makeText(MainActivity.this, "2× image reconstructed.", Toast.LENGTH_LONG).show();
                });
            } catch (Exception e) {
                if (result != null && result.bitmap != null && !result.bitmap.isRecycled()) result.bitmap.recycle();
                String failure = "JPEG RECONSTRUCTION FAILED\n" + e.getClass().getSimpleName() + ": " + e.getMessage()
                        + "\nSource: " + sourceDescription + "\nSelected frames: " + selected.size();
                runOnUiThread(() -> {
                    previewInProgress = false;
                    captureStatus.setText("JPEG reconstruction failed: " + e.getMessage());
                    latestReport = failure;
                    DiagnosticsStore.saveReport(MainActivity.this, latestReport);
                    reportView.setText(latestReport);
                    Toast.makeText(MainActivity.this, "Reconstruction failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }, "JpegSuperResolution").start();
    }

    private void startJpegCapture(int frameCount) {
        if(jpegCapture!=null) { Toast.makeText(this,"A JPEG capture sequence is already running.",Toast.LENGTH_SHORT).show(); return; }
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED) {
            pendingJpegFrameCount=frameCount;
            requestPermissions(new String[]{Manifest.permission.CAMERA},CAMERA_PERMISSION_REQUEST); return;
        }
        if(dngFolderUri==null) { pendingJpegFrameCount=frameCount; chooseDngFolder(); return; }
        captureStatus.setText("Preparing "+frameCount+" JPEG frames…");
        jpegCapture=new JpegBurstCapture(this,dngFolderUri,new JpegBurstCapture.Listener() {
            @Override public void onStatus(String message) { captureStatus.setText(message); }
            @Override public void onProgress(int completed,int requested,String detail) {
                captureStatus.setText("Saved "+completed+"/"+requested+" JPEG files\n"+detail);
            }
            @Override public void onComplete(List<String> files) {
                StringBuilder summary=new StringBuilder("JPEG BURST COMPLETE — ").append(files.size()).append(" files saved.");
                for(String file:files) summary.append("\n").append(file);
                latestReport=latestReport+"\n\n"+summary; reportView.setText(latestReport);
                captureStatus.setText("JPEG capture complete — "+files.size()+" files saved.");
                jpegCapture=null;
                Toast.makeText(MainActivity.this,files.size()+" JPEG frames saved.",Toast.LENGTH_LONG).show();
            }
            @Override public void onError(String message) {
                captureStatus.setText("JPEG CAPTURE FAILED\n"+message); jpegCapture=null;
                Toast.makeText(MainActivity.this,message,Toast.LENGTH_LONG).show();
            }
        });
        jpegCapture.start(frameCount);
    }

    private void startDngCapture(int frameCount) {
        if (rawCapture != null) {
            Toast.makeText(this, "A RAW capture sequence is already running.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            pendingFrameCount = frameCount;
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_PERMISSION_REQUEST);
            return;
        }
        if (dngFolderUri == null) {
            pendingFrameCount = frameCount;
            chooseDngFolder();
            return;
        }
        captureStatus.setText("Preparing " + frameCount + "-frame RAW capture…");
        rawCapture = new RawDngCapture(this, dngFolderUri, new RawDngCapture.Listener() {
            @Override public void onStatus(String message) {
                captureStatus.setText(message);
            }
            @Override public void onProgress(int completed, int requested, String detail) {
                captureStatus.setText("Saved " + completed + "/" + requested + " DNG files\n" + detail);
            }
            @Override public void onComplete(List<String> diagnostics) {
                StringBuilder summary = new StringBuilder("CAPTURE COMPLETE — ")
                        .append(diagnostics.size()).append(" DNG files saved.");
                for (String line : diagnostics) summary.append("\n").append(line);
                captureStatus.setText("Capture complete — " + diagnostics.size() + " DNG files saved.");
                latestReport = latestReport + "\n\nRAW / DNG CAPTURE VALIDATION\n" + summary;
                reportView.setText(latestReport);
                rawCapture = null;
                Toast.makeText(MainActivity.this, diagnostics.size() + " DNG frames saved.", Toast.LENGTH_LONG).show();
            }
            @Override public void onError(String message) {
                captureStatus.setText("CAPTURE FAILED\n" + message);
                rawCapture = null;
                Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
            }
        });
        rawCapture.start(frameCount);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == SELECT_JPEG_FILES_REQUEST) {
            if (resultCode == RESULT_OK && data != null) processJpegFiles(data);
            else captureStatus.setText("JPEG selection cancelled.");
            return;
        }
        if (requestCode == SELECT_DNG_FILES_REQUEST) {
            if (resultCode == RESULT_OK && data != null) analyzeDngFiles(data);
            else captureStatus.setText("DNG analysis selection cancelled.");
            return;
        }
        if (requestCode == SELECT_PREVIEW_DNG_REQUEST) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                generateRgbPreview(data.getData());
            } else {
                captureStatus.setText("RGB preview selection cancelled.");
            }
            return;
        }
        if (requestCode == SAVE_PREVIEW_REQUEST) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                saveRgbPreviewTo(data.getData());
            }
            return;
        }
        if (requestCode == SELECT_DNG_FOLDER_REQUEST) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                dngFolderUri = data.getData();
                int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                try {
                    getContentResolver().takePersistableUriPermission(dngFolderUri, flags);
                } catch (SecurityException ignored) {
                    // The selected provider may grant only transient access; report it as selected for this run.
                }
                getPreferences(MODE_PRIVATE).edit().putString("dng_folder_uri", dngFolderUri.toString()).apply();
                captureStatus.setText("DNG folder selected.");
                if (pendingJpegFrameCount > 0) {
                    int count = pendingJpegFrameCount; pendingJpegFrameCount = 0; startJpegCapture(count);
                } else if (pendingFrameCount > 0) {
                    int count = pendingFrameCount; pendingFrameCount = 0; startDngCapture(count);
                }
            } else {
                pendingFrameCount = 0;
                pendingJpegFrameCount = 0;
                captureStatus.setText("Folder selection cancelled. Choose a save folder before capturing.");
            }
            return;
        }
        if (requestCode != SAVE_REPORT_REQUEST || resultCode != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (uri == null) {
            Toast.makeText(this, "No save location was selected.", Toast.LENGTH_SHORT).show();
            return;
        }
        try (OutputStream stream = getContentResolver().openOutputStream(uri, "w")) {
            if (stream == null) throw new IOException("Unable to open the selected destination.");
            stream.write(latestReport.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            stream.flush();
            Toast.makeText(this, "Report saved successfully.", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "Could not save report: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void saveRgbPreviewTo(Uri uri) {
        if (latestPreview == null || latestPreview.isRecycled()) {
            Toast.makeText(this, "RGB preview is no longer available.", Toast.LENGTH_SHORT).show();
            return;
        }
        try (OutputStream stream = getContentResolver().openOutputStream(uri, "w")) {
            if (stream == null) throw new IOException("Unable to open the selected destination.");
            if (!latestPreview.compress(Bitmap.CompressFormat.JPEG, 95, stream)) {
                throw new IOException("JPEG encoder did not complete.");
            }
            stream.flush();
            Toast.makeText(this, "RGB preview saved successfully.", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "Could not save RGB preview: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onDestroy() {
        if (rawCapture != null) { rawCapture.close(); rawCapture = null; }
        if (jpegCapture != null) { jpegCapture.close(); jpegCapture = null; }
        if (latestPreview != null && !latestPreview.isRecycled()) {
            latestPreview.recycle();
            latestPreview = null;
        }
        super.onDestroy();
    }

    private String buildReport() throws Exception {
        StringBuilder out = new StringBuilder();
        out.append("DEVICE\n");
        out.append("Model: ").append(Build.MODEL).append('\n');
        out.append("Manufacturer: ").append(Build.MANUFACTURER).append('\n');
        out.append("Android: ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        out.append("App: 0.1.0  |  Camera2 capability probe\n");
        out.append("\nIMPORTANT\n");
        out.append("OIS is a stabilizer, not a user-commandable pixel-shift actuator. This report checks what Android actually exposes.\n");

        CameraManager manager = (CameraManager) getSystemService(CAMERA_SERVICE);
        String[] ids = manager.getCameraIdList();
        out.append("\nCAMERA IDS: ").append(Arrays.toString(ids)).append("\n");

        for (String id : ids) {
            CameraCharacteristics c = manager.getCameraCharacteristics(id);
            out.append("\n================================================\n");
            out.append("CAMERA ").append(id).append("  (").append(lensFacing(c.get(CameraCharacteristics.LENS_FACING))).append(")\n");
            Integer level = c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL);
            out.append("Hardware level: ").append(hardwareLevel(level)).append('\n');
            out.append("Capabilities: ").append(capabilities(c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES))).append('\n');
            appendSize(out, "Pixel array", c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE));
            appendRect(out, "Pre-correction active array", c.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE));
            appendRect(out, "Active array", c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE));

            float[] focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
            out.append("Focal lengths: ").append(focal == null ? "not reported" : Arrays.toString(focal)).append('\n');
            float[] apertures = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES);
            out.append("Apertures: ").append(apertures == null ? "not reported" : Arrays.toString(apertures)).append('\n');
            int[] ois = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION);
            out.append("OIS modes: ").append(ois == null ? "not reported" : Arrays.toString(ois)).append('\n');

            Range<Integer> iso = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
            out.append("ISO range: ").append(iso == null ? "not reported" : iso.toString()).append('\n');
            Range<Long> exposure = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
            out.append("Exposure range (ns): ").append(exposure == null ? "not reported" : exposure.toString()).append('\n');

            StreamConfigurationMap normal = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (normal != null) {
                out.append("\nSTANDARD OUTPUT SIZES\n");
                appendSizes(out, "RAW_SENSOR", normal.getOutputSizes(ImageFormat.RAW_SENSOR));
                appendSizes(out, "JPEG", normal.getOutputSizes(ImageFormat.JPEG));
                appendSizes(out, "YUV_420_888", normal.getOutputSizes(ImageFormat.YUV_420_888));
                appendSizes(out, "RAW high-resolution", normal.getHighResolutionOutputSizes(ImageFormat.RAW_SENSOR));
            } else {
                out.append("Standard stream configuration map: unavailable\n");
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                StreamConfigurationMap maximum = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION);
                if (maximum != null) {
                    out.append("\nMAXIMUM-RESOLUTION STREAM MAP\n");
                    appendSizes(out, "RAW_SENSOR", maximum.getOutputSizes(ImageFormat.RAW_SENSOR));
                    appendSizes(out, "JPEG", maximum.getOutputSizes(ImageFormat.JPEG));
                    appendSizes(out, "YUV_420_888", maximum.getOutputSizes(ImageFormat.YUV_420_888));
                } else {
                    out.append("\nMaximum-resolution stream map: not exposed\n");
                }
            }

            Integer maxRaw = c.get(CameraCharacteristics.REQUEST_MAX_NUM_OUTPUT_RAW);
            Integer maxProc = c.get(CameraCharacteristics.REQUEST_MAX_NUM_OUTPUT_PROC);
            Integer maxStalling = c.get(CameraCharacteristics.REQUEST_MAX_NUM_OUTPUT_PROC_STALLING);
            out.append("\nSimultaneous output limits: RAW=").append(maxRaw)
                    .append(", processed=").append(maxProc)
                    .append(", processed-stalling=").append(maxStalling).append('\n');
        }
        out.append("\nNEXT STEP\n");
        out.append("Share this complete report. We will use the actual RAW dimensions and stream modes to choose the capture pipeline.\n");
        return out.toString();
    }

    private static void appendSizes(StringBuilder out, String label, Size[] sizes) {
        out.append(label).append(": ");
        if (sizes == null || sizes.length == 0) {
            out.append("not exposed\n");
            return;
        }
        List<String> values = new ArrayList<>();
        for (Size s : sizes) values.add(s.getWidth() + "x" + s.getHeight() + " (" + String.format(Locale.US, "%.2f", (s.getWidth() * (double) s.getHeight()) / 1_000_000.0) + " MP)");
        out.append(String.join(", ", values)).append('\n');
    }

    private static void appendSize(StringBuilder out, String label, Size size) {
        out.append(label).append(": ").append(size == null ? "not reported" : size.getWidth() + "x" + size.getHeight()).append('\n');
    }

    private static void appendRect(StringBuilder out, String label, android.graphics.Rect rect) {
        out.append(label).append(": ").append(rect == null ? "not reported" : rect.flattenToString()).append('\n');
    }

    private static String capabilities(int[] values) {
        if (values == null) return "not reported";
        StringBuilder s = new StringBuilder(Arrays.toString(values)).append(" [");
        List<String> labels = new ArrayList<>();
        for (int value : values) labels.add(capabilityName(value));
        s.append(String.join(", ", labels)).append(']');
        return s.toString();
    }

    private static String capabilityName(int value) {
        switch (value) {
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE: return "BACKWARD_COMPATIBLE";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR: return "MANUAL_SENSOR";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING: return "MANUAL_POST_PROCESSING";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW: return "RAW";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE: return "BURST_CAPTURE";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA: return "LOGICAL_MULTI_CAMERA";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR: return "ULTRA_HIGH_RESOLUTION_SENSOR";
            default: return "CAP_" + value;
        }
    }

    private static String hardwareLevel(Integer value) {
        if (value == null) return "unknown";
        switch (value) {
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY: return "LEGACY";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED: return "LIMITED";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL: return "FULL";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3: return "LEVEL_3";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL: return "EXTERNAL";
            default: return "unknown (" + value + ")";
        }
    }

    private static String lensFacing(Integer value) {
        if (value == null) return "unknown";
        if (value == CameraCharacteristics.LENS_FACING_BACK) return "back";
        if (value == CameraCharacteristics.LENS_FACING_FRONT) return "front";
        if (value == CameraCharacteristics.LENS_FACING_EXTERNAL) return "external";
        return "unknown";
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
