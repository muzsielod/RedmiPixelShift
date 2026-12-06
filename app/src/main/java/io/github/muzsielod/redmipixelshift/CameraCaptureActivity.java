package io.github.muzsielod.redmipixelshift;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.Size;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.graphics.SurfaceTexture;
import android.view.TextureView;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

public final class CameraCaptureActivity extends Activity {
    private static final int REQUEST_CAMERA = 81;
    private static final int REQUEST_FOLDER = 82;
    private TextureView preview;
    private AspectRatioFrameLayout previewFrame;
    private View focusMarker;
    private TextView status;
    private Button countButton;
    private Button shutterButton;
    private ImageView galleryPreview;
    private Button galleryButton;
    private CameraManager cameraManager;
    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private Surface previewSurface;
    private CaptureRequest.Builder previewRequest;
    private CameraCharacteristics characteristics;
    private String cameraId;
    private Size previewSize;
    private Uri folder;
    private int frameCount = 4;
    private int pendingCount;
    private volatile Float selectedFocusDiopters;
    private final AtomicBoolean busy = new AtomicBoolean(false);
    private JpegBurstCapture burst;
    private Bitmap lastResult;
    private boolean opening;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        CrashLog.install(this);
        cameraManager = (CameraManager) getSystemService(CAMERA_SERVICE);
        folder = readSavedFolder();
        buildUi();
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            status.setText(folder == null ? "Choose a save folder to begin" : "Point at your subject · tap to focus");
        } else {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA);
        }
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xff171713);

        previewFrame = new AspectRatioFrameLayout(this);
        previewFrame.setBackgroundColor(Color.BLACK);
        preview = new TextureView(this);
        preview.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
                openPreviewCamera();
            }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) { updatePreviewTransform(); }
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
                closePreviewCamera();
                return true;
            }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) { }
        });
        preview.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_UP) {
                focusAt(event.getX(), event.getY(), v.getWidth(), v.getHeight());
                return true;
            }
            return true;
        });
        previewFrame.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        preview.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> updatePreviewTransform());
        focusMarker = new View(this);
        android.graphics.drawable.GradientDrawable ring = new android.graphics.drawable.GradientDrawable();
        ring.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        ring.setColor(Color.TRANSPARENT);
        ring.setStroke(dp(2), 0xffffd36b);
        focusMarker.setBackground(ring);
        focusMarker.setVisibility(View.GONE);
        FrameLayout.LayoutParams markerParams = new FrameLayout.LayoutParams(dp(54), dp(54));
        previewFrame.addView(focusMarker, markerParams);
        root.addView(previewFrame, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(18), dp(12), dp(18), dp(16));
        panel.setBackgroundColor(0xffd9cdb5);

        status = new TextView(this);
        status.setText("Point at your subject · tap to focus");
        status.setTextColor(0xff514638);
        status.setTextSize(12);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, 0, 0, dp(10));
        status.setContentDescription("Capture status.");
        panel.addView(status, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER);
        countButton = new Button(this);
        styleButton(countButton);
        countButton.setText("4 FRAMES");
        countButton.setOnClickListener(v -> {
            frameCount = frameCount == 4 ? 8 : 4;
            countButton.setText(frameCount + " FRAMES");
        });
        countButton.setOnLongClickListener(v -> {
            if (busy.get()) {
                Toast.makeText(CameraCaptureActivity.this,
                        "Diagnostics are unavailable during capture or reconstruction.",
                        Toast.LENGTH_SHORT).show();
                return true;
            }
            startActivity(new Intent(CameraCaptureActivity.this, MainActivity.class));
            return true;
        });
        countButton.setContentDescription("Frame count. Tap to switch between 4 and 8 frames. Long-press to open diagnostics.");
        controls.addView(countButton, new LinearLayout.LayoutParams(0, dp(58), 1f));

        shutterButton = new Button(this);
        styleButton(shutterButton);
        shutterButton.setText("●");
        shutterButton.setTextSize(26);
        shutterButton.setBackground(roundBackground(0xff405044, 0xff29372f, dp(34)));
        LinearLayout.LayoutParams shutterParams = new LinearLayout.LayoutParams(dp(76), dp(76));
        shutterParams.setMargins(dp(14), 0, dp(14), 0);
        controls.addView(shutterButton, shutterParams);
        shutterButton.setOnClickListener(v -> startCapture(frameCount));

        FrameLayout gallerySlot = new FrameLayout(this);
        LinearLayout.LayoutParams galleryParams = new LinearLayout.LayoutParams(0, dp(58), 1f);
        gallerySlot.setLayoutParams(galleryParams);

        galleryButton = new Button(this);
        styleButton(galleryButton);
        galleryButton.setText("GALLERY");
        galleryButton.setOnClickListener(v -> openGallery());
        gallerySlot.addView(galleryButton, new FrameLayout.LayoutParams(-1, -1));

        galleryPreview = new ImageView(this);
        galleryPreview.setScaleType(ImageView.ScaleType.CENTER_CROP);
        galleryPreview.setBackground(roundBackground(0xff76634d, 0xff514638, dp(8)));
        galleryPreview.setVisibility(View.GONE);
        galleryPreview.setContentDescription("Latest merged photo. Tap to open gallery.");
        galleryPreview.setOnClickListener(v -> openGallery());
        gallerySlot.addView(galleryPreview, new FrameLayout.LayoutParams(-1, -1));
        controls.addView(gallerySlot);
        panel.addView(controls);
        root.addView(panel, new LinearLayout.LayoutParams(-1, -2));
        setContentView(root);
    }

    private void styleButton(Button button) {
        button.setTextColor(0xfffff1dc);
        button.setTextSize(12);
        button.setAllCaps(false);
        button.setBackground(roundBackground(0xff76634d, 0xff514638, dp(8)));
        button.setElevation(0);
    }

    private android.graphics.drawable.GradientDrawable roundBackground(int fill, int stroke, int radius) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radius);
        d.setStroke(dp(1), stroke);
        return d;
    }

    private Uri readSavedFolder() {
        String saved = getPreferences(MODE_PRIVATE).getString("capture_folder_uri", null);
        return saved == null ? null : Uri.parse(saved);
    }

    private void openGallery() {
        String saved = getPreferences(MODE_PRIVATE).getString("last_output_uri", null);
        if (saved == null) {
            Toast.makeText(this, "Your reconstructed photos will appear here after the first capture.", Toast.LENGTH_LONG).show();
            return;
        }
        Uri image = Uri.parse(saved);
        Intent view = new Intent(Intent.ACTION_VIEW);
        view.setDataAndType(image, "image/jpeg");
        view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(view, "Open latest reconstruction"));
        } catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(this, "No gallery app is available to open this image.", Toast.LENGTH_LONG).show();
        }
    }

    private void chooseFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_FOLDER);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_FOLDER) return;
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            pendingCount = 0;
            setStatus("Folder selection cancelled");
            return;
        }
        folder = data.getData();
        int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        getContentResolver().takePersistableUriPermission(folder, flags);
        getPreferences(MODE_PRIVATE).edit().putString("capture_folder_uri", folder.toString()).apply();
        setStatus("Save folder ready · tap the shutter");
        if (pendingCount > 0) {
            int count = pendingCount;
            pendingCount = 0;
            startCapture(count);
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQUEST_CAMERA && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            if (pendingCount > 0) {
                int count = pendingCount;
                pendingCount = 0;
                startCapture(count);
            } else {
                setStatus("Point at your subject · tap to focus");
                if (preview != null && preview.isAvailable()) openPreviewCamera();
            }
        } else if (requestCode == REQUEST_CAMERA) {
            setStatus("Camera permission is required");
        }
    }

    private void openPreviewCamera() {
        if (opening || camera != null || busy.get() || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        try {
            if (cameraThread == null) {
                cameraThread = new HandlerThread("PixelShiftPreview");
                cameraThread.start();
                cameraHandler = new Handler(cameraThread.getLooper());
            }
            cameraId = null;
            for (String id : cameraManager.getCameraIdList()) {
                CameraCharacteristics c = cameraManager.getCameraCharacteristics(id);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK
                        && map != null && map.getOutputSizes(SurfaceTexture.class) != null) {
                    cameraId = id;
                    characteristics = c;
                    Size[] jpegSizes = map.getOutputSizes(ImageFormat.JPEG);
                    Size jpegSize = largestSize(jpegSizes);
                    previewSize = choosePreviewSize(map.getOutputSizes(SurfaceTexture.class), jpegSize);
                    updatePreviewAspect();
                    break;
                }
            }
            if (cameraId == null) throw new IllegalStateException("No rear preview camera is available");
            opening = true;
            cameraManager.openCamera(cameraId, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice opened) {
                    opening = false;
                    if (isFinishing() || busy.get()) { opened.close(); return; }
                    camera = opened;
                    createPreviewSession();
                }
                @Override public void onDisconnected(CameraDevice disconnected) {
                    opening = false; disconnected.close(); if (camera == disconnected) camera = null;
                }
                @Override public void onError(CameraDevice failed, int error) {
                    opening = false; failed.close(); if (camera == failed) camera = null;
                    setStatus("Camera error " + error);
                }
            }, cameraHandler);
        } catch (Exception e) {
            opening = false;
            setStatus("Preview unavailable: " + describe(e));
        }
    }

    private Size largestSize(Size[] sizes) {
        if (sizes == null || sizes.length == 0) return null;
        Size best = sizes[0];
        for (Size size : sizes) {
            if ((long) size.getWidth() * size.getHeight() > (long) best.getWidth() * best.getHeight()) best = size;
        }
        return best;
    }

    private Size choosePreviewSize(Size[] sizes, Size photoSize) {
        if (sizes == null || sizes.length == 0) return new Size(1280, 960);
        double targetRatio = photoSize == null ? 4.0 / 3.0
                : Math.max(photoSize.getWidth(), photoSize.getHeight())
                / (double) Math.min(photoSize.getWidth(), photoSize.getHeight());
        Size best = sizes[0];
        double bestScore = Double.MAX_VALUE;
        final double preferredArea = 1920.0 * 1440.0;
        for (Size size : sizes) {
            double ratio = Math.max(size.getWidth(), size.getHeight())
                    / (double) Math.min(size.getWidth(), size.getHeight());
            double ratioError = Math.abs(ratio - targetRatio);
            long area = (long) size.getWidth() * size.getHeight();
            double resolutionReward = Math.min(area, (long) preferredArea) / preferredArea;
            double oversizePenalty = area > preferredArea ? 0.05 : 0.0;
            double score = ratioError * 10.0 - resolutionReward + oversizePenalty;
            if (score < bestScore) { best = size; bestScore = score; }
        }
        return best;
    }

    /**
     * Match the preview viewport to the displayed camera stream. Camera2's
     * TextureView stream is already oriented by the camera pipeline; rotating
     * its transform again causes a second rotation and a distorted/cropped
     * view. Keep the stream untouched and letterbox it at its true aspect.
     */
    private void updatePreviewAspect() {
        if (previewFrame == null || previewSize == null || characteristics == null) return;
        int sensor = valueOrZero(characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION));
        boolean quarterTurn = sensor % 180 != 0;
        int shownWidth = quarterTurn ? previewSize.getHeight() : previewSize.getWidth();
        int shownHeight = quarterTurn ? previewSize.getWidth() : previewSize.getHeight();
        previewFrame.setAspectRatio(shownWidth, shownHeight);
    }

    private void createPreviewSession() {
        if (camera == null || preview == null || !preview.isAvailable()) return;
        try {
            SurfaceTexture texture = preview.getSurfaceTexture();
            if (texture == null) return;
            texture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            previewSurface = new Surface(texture);
            Surface surface = previewSurface;
            camera.createCaptureSession(Collections.singletonList(surface), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession configured) {
                    if (camera == null || busy.get()) { configured.close(); surface.release(); return; }
                    session = configured;
                    try {
                        previewRequest = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                        previewRequest.addTarget(surface);
                        previewRequest.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
                        if (supports(CaptureRequest.CONTROL_AF_MODE))
                            previewRequest.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                        if (supports(CaptureRequest.CONTROL_AE_MODE))
                            previewRequest.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
                        configured.setRepeatingRequest(previewRequest.build(), null, cameraHandler);
                        updatePreviewTransform();
                        setStatus("Point at your subject · tap to focus");
                    } catch (Exception e) { setStatus("Preview request failed: " + describe(e)); }
                }
                @Override public void onConfigureFailed(CameraCaptureSession failed) {
                    failed.close(); surface.release(); setStatus("Could not configure live preview");
                }
            }, cameraHandler);
        } catch (Exception e) { setStatus("Preview session failed: " + describe(e)); }
    }

    private boolean supports(CaptureRequest.Key<?> key) {
        List<CaptureRequest.Key<?>> keys = characteristics == null ? null : characteristics.getAvailableCaptureRequestKeys();
        return keys != null && keys.contains(key);
    }

    private void focusAt(float x, float y, int viewWidth, int viewHeight) {
        if (session == null || camera == null || previewRequest == null || characteristics == null || busy.get()) return;
        Rect active = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        if (active == null) { setStatus("Touch focus is not exposed by this camera"); return; }
        int maxAf = valueOrZero(characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF));
        int maxAe = valueOrZero(characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE));
        if (maxAf == 0 && maxAe == 0) { setStatus("Camera does not expose touch metering regions"); return; }

        // Convert the displayed point back to sensor-native coordinates. The
        // preview itself is not transformed; only the focus coordinate is.
        float displayX = Math.max(0f, Math.min(1f, x / Math.max(1, viewWidth)));
        float displayY = Math.max(0f, Math.min(1f, y / Math.max(1, viewHeight)));
        int sensor = valueOrZero(characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION));
        int displayRotation = getWindowManager().getDefaultDisplay().getRotation();
        int displayDegrees = displayRotation == Surface.ROTATION_90 ? 90
                : displayRotation == Surface.ROTATION_180 ? 180
                : displayRotation == Surface.ROTATION_270 ? 270 : 0;
        int relative = (sensor - displayDegrees + 360) % 360;
        float bufferX, bufferY;
        if (relative == 90) {
            bufferX = displayY;
            bufferY = 1f - displayX;
        } else if (relative == 180) {
            bufferX = 1f - displayX;
            bufferY = 1f - displayY;
        } else if (relative == 270) {
            bufferX = 1f - displayY;
            bufferY = displayX;
        } else {
            bufferX = displayX;
            bufferY = displayY;
        }
        float sx = Math.max(0f, Math.min(1f, bufferX));
        float sy = Math.max(0f, Math.min(1f, bufferY));

        int centerX = active.left + Math.round(sx * active.width());
        int centerY = active.top + Math.round(sy * active.height());
        int halfW = Math.max(1, active.width() / 12);
        int halfH = Math.max(1, active.height() / 12);
        Rect region = new Rect(
                Math.max(active.left, centerX - halfW),
                Math.max(active.top, centerY - halfH),
                Math.min(active.right, centerX + halfW),
                Math.min(active.bottom, centerY + halfH));
        MeteringRectangle metering = new MeteringRectangle(region, MeteringRectangle.METERING_WEIGHT_MAX);
        try {
            if (supports(CaptureRequest.CONTROL_AF_REGIONS) && maxAf > 0)
                previewRequest.set(CaptureRequest.CONTROL_AF_REGIONS, new MeteringRectangle[]{metering});
            if (supports(CaptureRequest.CONTROL_AE_REGIONS) && maxAe > 0)
                previewRequest.set(CaptureRequest.CONTROL_AE_REGIONS, new MeteringRectangle[]{metering});
            if (supports(CaptureRequest.CONTROL_AF_MODE))
                previewRequest.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO);
            previewRequest.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START);
            float offsetX = (previewFrame.getWidth() - viewWidth) / 2f;
            float offsetY = (previewFrame.getHeight() - viewHeight) / 2f;
            focusMarker.setX(offsetX + Math.max(0, Math.min(viewWidth - dp(54), x - dp(27))));
            focusMarker.setY(offsetY + Math.max(0, Math.min(viewHeight - dp(54), y - dp(27))));
            focusMarker.setVisibility(View.VISIBLE);
            session.capture(previewRequest.build(), new CameraCaptureSession.CaptureCallback() {
                @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest r, TotalCaptureResult result) {
                    Float distance = result.get(CaptureResult.LENS_FOCUS_DISTANCE);
                    if (distance != null && Float.isFinite(distance) && distance >= 0f)
                        selectedFocusDiopters = distance;
                    try {
                        previewRequest.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE);
                        session.setRepeatingRequest(previewRequest.build(), null, cameraHandler);
                    } catch (Exception e) { setStatus("Focus request failed: " + describe(e)); }
                    setStatus("Focus set · shutter captures " + frameCount + " frames");
                }
            }, cameraHandler);
        } catch (Exception e) { setStatus("Touch focus failed: " + describe(e)); }
    }

    private int valueOrZero(Integer value) { return value == null ? 0 : value; }

    private void startCapture(int count) {
        if (!busy.compareAndSet(false, true)) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            busy.set(false);
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA);
            pendingCount = count;
            return;
        }
        if (folder == null) {
            busy.set(false);
            pendingCount = count;
            chooseFolder();
            return;
        }
        shutterButton.setEnabled(false);
        countButton.setEnabled(false);
        setStatus("Preparing " + count + "-frame capture…");
        closePreviewCamera();
        burst = new JpegBurstCapture(this, folder, new JpegBurstCapture.Listener() {
            @Override public void onStatus(String message) { setStatus(message); }
            @Override public void onProgress(int done, int total, String detail) {
                setStatus("Saving originals " + done + "/" + total + " · " + detail);
            }
            @Override public void onComplete(List<String> files) {
                burst = null;
                setStatus("All " + files.size() + " originals saved · starting reconstruction…");
                processCapturedFiles(files);
            }
            @Override public void onError(String message) {
                burst = null;
                busy.set(false);
                setStatus("Capture failed: " + message);
                shutterButton.setEnabled(true);
                countButton.setEnabled(true);
                openPreviewCamera();
            }
        }, selectedFocusDiopters);
        burst.start(count);
    }

    private void processCapturedFiles(List<String> names) {
        DiagnosticsStore.saveCapture(this, folder, names,
                "LATEST CAMERA JPEG BURST\nFrames captured: " + names.size()
                        + "\nCapture folder: " + folder + "\n\nReconstruction report pending…\n");
        new Thread(() -> {
            Bitmap resultBitmap = null;
            try {
                List<Uri> uris = findCapturedUris(names);
                if (uris.size() != names.size())
                    throw new IllegalStateException("Only found " + uris.size() + " of " + names.size() + " saved frames.");
                JpegSuperResolution.Result result = JpegSuperResolution.process(uris, getContentResolver());
                resultBitmap = result.bitmap;
                StringBuilder diagnostic = new StringBuilder(result.report);
                diagnostic.append("\nCapture folder: ").append(folder).append("\nInput files:\n");
                for (String name : names) diagnostic.append(" - ").append(name).append("\n");
                DiagnosticsStore.saveCapture(this, folder, names, diagnostic.toString());
                String first = names.get(0);
                String prefix = first.endsWith("_01.jpg") ? first.substring(0, first.length() - 7) : "RedmiPixelShift";
                String outputName = prefix + "_2x.jpg";
                Uri output = DocumentsContract.createDocument(getContentResolver(),
                        DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder)),
                        "image/jpeg", outputName);
                if (output == null) throw new IllegalStateException("Could not create the reconstructed image in the selected folder.");
                try (OutputStream stream = getContentResolver().openOutputStream(output, "w")) {
                    if (stream == null) throw new IllegalStateException("Could not open the reconstructed image destination.");
                    if (!resultBitmap.compress(Bitmap.CompressFormat.JPEG, 96, stream))
                        throw new IllegalStateException("JPEG encoder could not write the reconstructed image.");
                    stream.flush();
                }
                getPreferences(MODE_PRIVATE).edit().putString("last_output_uri", output.toString()).apply();
                DiagnosticsStore.appendReport(this, "\nOutput file: " + outputName + "\nOutput URI: " + output + "\nSave status: SUCCESS\n");
                Bitmap display = resultBitmap;
                runOnUiThread(() -> {
                    Bitmap previous = lastResult;
                    lastResult = display;
                    galleryPreview.setImageBitmap(display);
                    galleryPreview.setVisibility(View.VISIBLE);
                    galleryButton.setVisibility(View.GONE);
                    if (previous != null && previous != display && !previous.isRecycled()) previous.recycle();
                    setStatus("Done · originals + 2× image saved in the same folder");
                    busy.set(false);
                    shutterButton.setEnabled(true);
                    countButton.setEnabled(true);
                    openPreviewCamera();
                    Toast.makeText(this, "Reconstruction saved: " + outputName, Toast.LENGTH_LONG).show();
                });
            } catch (Exception e) {
                if (resultBitmap != null && !resultBitmap.isRecycled()) resultBitmap.recycle();
                DiagnosticsStore.appendReport(this, "\nCAMERA RECONSTRUCTION OUTPUT FAILED\n"
                        + e.getClass().getSimpleName() + ": " + e.getMessage() + "\n");
                runOnUiThread(() -> {
                    setStatus("Reconstruction failed; original frames remain saved. " + describe(e));
                    busy.set(false);
                    shutterButton.setEnabled(true);
                    countButton.setEnabled(true);
                    openPreviewCamera();
                    Toast.makeText(this, "Reconstruction failed: " + describe(e), Toast.LENGTH_LONG).show();
                });
            }
        }, "PixelShiftAutoReconstruction").start();
    }

    private List<Uri> findCapturedUris(List<String> names) throws Exception {
        Map<String, Uri> found = new HashMap<>();
        String treeId = DocumentsContract.getTreeDocumentId(folder);
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, treeId);
        String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME};
        try (Cursor cursor = getContentResolver().query(children, columns, null, null, null)) {
            if (cursor == null) throw new IllegalStateException("Could not list the selected save folder.");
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

    private void closePreviewCamera() {
        opening = false;
        if (session != null) {
            try { session.stopRepeating(); } catch (Exception ignored) { }
            session.close();
            session = null;
        }
        if (camera != null) {
            camera.close();
            camera = null;
        }
        previewRequest = null;
        if (previewSurface != null) { previewSurface.release(); previewSurface = null; }
        if (cameraThread != null) {
            cameraThread.quitSafely();
            cameraThread = null;
            cameraHandler = null;
        }
    }

    private void setStatus(String message) {
        runOnUiThread(() -> { if (status != null) status.setText(message); });
    }

    private String describe(Exception e) {
        return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }



    /**
     * Rotate the camera's native stream into display orientation and center-crop
     * it. TextureView otherwise stretches a landscape stream into portrait bounds.
     */
    private void updatePreviewTransform() {
        updatePreviewAspect();
    }

    /**
     * Measures every child to the same centered aspect-ratio viewport. This
     * keeps the TextureView and focus marker aligned while leaving unused
     * preview space black instead of stretching or cropping the image.
     */
    private static final class AspectRatioFrameLayout extends FrameLayout {
        private float aspectRatio = 4f / 3f;

        AspectRatioFrameLayout(Activity context) {
            super(context);
            setClipChildren(true);
        }

        void setAspectRatio(int width, int height) {
            if (width <= 0 || height <= 0) return;
            float ratio = width / (float) height;
            if (Math.abs(ratio - aspectRatio) < 0.0005f) return;
            aspectRatio = ratio;
            requestLayout();
        }

        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int width = MeasureSpec.getSize(widthMeasureSpec);
            int height = MeasureSpec.getSize(heightMeasureSpec);
            setMeasuredDimension(width, height);
            int childWidth = width;
            int childHeight = height;
            if (height > 0 && width / (float) height > aspectRatio) {
                childWidth = Math.round(height * aspectRatio);
            } else if (width > 0) {
                childHeight = Math.round(width / aspectRatio);
            }
            int childWidthSpec = MeasureSpec.makeMeasureSpec(childWidth, MeasureSpec.EXACTLY);
            int childHeightSpec = MeasureSpec.makeMeasureSpec(childHeight, MeasureSpec.EXACTLY);
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                if (i == 0) {
                    // The TextureView fills only the correctly proportioned viewport.
                    child.measure(childWidthSpec, childHeightSpec);
                } else {
                    // Overlay controls (such as the 54dp focus ring) retain their
                    // own layout dimensions rather than being stretched to preview size.
                    measureChild(child, widthMeasureSpec, heightMeasureSpec);
                }
            }
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int width = right - left;
            int height = bottom - top;
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                int childWidth = child.getMeasuredWidth();
                int childHeight = child.getMeasuredHeight();
                if (i == 0) {
                    int childLeft = (width - childWidth) / 2;
                    int childTop = (height - childHeight) / 2;
                    child.layout(childLeft, childTop, childLeft + childWidth, childTop + childHeight);
                } else {
                    // FrameLayout overlays are positioned from the frame origin;
                    // focusAt() adds the viewport's centering offset.
                    child.layout(0, 0, childWidth, childHeight);
                }
            }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (preview != null && preview.isAvailable() && !busy.get()) openPreviewCamera();
    }

    @Override protected void onPause() {
        closePreviewCamera();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (burst != null) { burst.close(); burst = null; }
        if (lastResult != null && !lastResult.isRecycled()) lastResult.recycle();
        super.onDestroy();
    }
}