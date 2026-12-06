package io.github.muzsielod.redmipixelshift;

import android.app.Activity;
import android.content.ContentResolver;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.DngCreator;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.util.Range;
import android.util.Size;

import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Sequential Camera2 RAW_SENSOR capture and DNG validation.
 * Only one RAW request is in flight at a time; each Image is paired with its
 * TotalCaptureResult by SENSOR_TIMESTAMP before DngCreator writes the file.
 */
final class RawDngCapture {
    interface Listener {
        void onStatus(String message);
        void onProgress(int completed, int requested, String detail);
        void onComplete(List<String> diagnostics);
        void onError(String message);
    }

    private final Activity activity;
    private final Uri treeUri;
    private final Listener listener;
    private final Handler mainHandler = new Handler(android.os.Looper.getMainLooper());
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private final Map<Long, TotalCaptureResult> results = new HashMap<>();
    private final Map<Long, Image> images = new HashMap<>();
    private final List<String> diagnostics = new ArrayList<>();

    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private ImageReader imageReader;
    private CameraCharacteristics characteristics;
    private CaptureRequest.Builder requestBuilder;
    private TotalCaptureResult meteringResult;
    private Size rawSize;
    private String cameraId;
    private String filePrefix;
    private int requestedFrames;
    private int completedFrames;
    private long captureToken;
    private boolean capturePending;
    private boolean meteringPending;
    private volatile boolean finished;
    private volatile boolean cleaned;

    RawDngCapture(Activity activity, Uri treeUri, Listener listener) {
        this.activity = activity;
        this.treeUri = treeUri;
        this.listener = listener;
    }

    void start(int frameCount) {
        if (frameCount != 4 && frameCount != 8) {
            fail("Only 4-frame and 8-frame validation sequences are supported.");
            return;
        }
        requestedFrames = frameCount;
        filePrefix = "RedmiPixelShift_" +
                new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
        cameraThread = new HandlerThread("RedmiPixelShift-Camera");
        cameraThread.start();
        cameraHandler = new Handler(cameraThread.getLooper());
        postStatus("Inspecting rear RAW camera…");
        try {
            CameraManager manager = (CameraManager) activity.getSystemService(Activity.CAMERA_SERVICE);
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics candidate = manager.getCameraCharacteristics(id);
                Integer facing = candidate.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    int[] capabilities = candidate.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
                    if (contains(capabilities, CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)) {
                        cameraId = id;
                        characteristics = candidate;
                        break;
                    }
                }
            }
            if (cameraId == null) {
                fail("No rear camera exposing RAW_SENSOR was found.");
                return;
            }
            StreamConfigurationMap map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            Size[] sizes = map == null ? null : map.getOutputSizes(android.graphics.ImageFormat.RAW_SENSOR);
            if (sizes == null || sizes.length == 0) {
                fail("The rear camera reports RAW capability but exposes no RAW_SENSOR output size.");
                return;
            }
            rawSize = largest(sizes);
            imageReader = ImageReader.newInstance(rawSize.getWidth(), rawSize.getHeight(),
                    android.graphics.ImageFormat.RAW_SENSOR, 2);
            imageReader.setOnImageAvailableListener(this::onImageAvailable, cameraHandler);
            postStatus("Opening rear camera " + cameraId + " at " +
                    rawSize.getWidth() + "×" + rawSize.getHeight() + " RAW…");
            manager.openCamera(cameraId, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice device) {
                    if (finished) { device.close(); return; }
                    camera = device;
                    createSession();
                }
                @Override public void onDisconnected(CameraDevice device) {
                    device.close();
                    fail("Camera disconnected during RAW capture.");
                }
                @Override public void onError(CameraDevice device, int error) {
                    device.close();
                    fail("Camera open error: " + cameraError(error));
                }
            }, cameraHandler);
        } catch (SecurityException e) {
            fail("Camera permission is missing: " + e.getMessage());
        } catch (Exception e) {
            fail("Could not initialize RAW capture: " + describe(e));
        }
    }

    private void createSession() {
        try {
            camera.createCaptureSession(Arrays.asList(imageReader.getSurface()),
                    new CameraCaptureSession.StateCallback() {
                        @Override public void onConfigured(CameraCaptureSession configured) {
                            if (finished) { configured.close(); return; }
                            session = configured;
                            try {
                                requestBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
                                requestBuilder.addTarget(imageReader.getSurface());
                                requestBuilder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
                                if (supports(CaptureRequest.CONTROL_AE_MODE)) {
                                    requestBuilder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
                                }
                                if (supports(CaptureRequest.CONTROL_AF_MODE)) {
                                    requestBuilder.set(CaptureRequest.CONTROL_AF_MODE,
                                            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                                }
                                if (supports(CaptureRequest.CONTROL_AWB_MODE)) {
                                    requestBuilder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO);
                                }
                                if (supports(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE)) {
                                    requestBuilder.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE,
                                            CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON);
                                }
                                int[] oisModes = characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION);
                                if (contains(oisModes, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
                                        && supports(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE)) {
                                    requestBuilder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                                            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON);
                                } else if (contains(oisModes, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)
                                        && supports(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE)) {
                                    requestBuilder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                                            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF);
                                }
                                meteringPending = true;
                                captureNext();
                                postStatus("Metering and focusing…");
                            } catch (Exception e) {
                                fail("Could not configure RAW capture request: " + describe(e));
                            }
                        }
                        @Override public void onConfigureFailed(CameraCaptureSession failed) {
                            fail("Camera2 could not configure a session for the full-resolution RAW stream.");
                        }
                    }, cameraHandler);
        } catch (Exception e) {
            fail("Could not create RAW capture session: " + describe(e));
        }
    }

    private void captureNext() {
        if (finished || session == null || capturePending) return;
        capturePending = true;
        final long token = ++captureToken;
        try {
            session.capture(requestBuilder.build(), new CameraCaptureSession.CaptureCallback() {
                @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest request,
                                                          TotalCaptureResult result) {
                    if (finished) return;
                    Long timestamp = result.get(android.hardware.camera2.CaptureResult.SENSOR_TIMESTAMP);
                    if (timestamp == null) {
                        fail("Camera result did not contain SENSOR_TIMESTAMP; cannot safely pair RAW pixels with metadata.");
                        return;
                    }
                    results.put(timestamp, result);
                    pairAvailable(timestamp);
                }
                @Override public void onCaptureFailed(CameraCaptureSession s, CaptureRequest request,
                                                      CaptureFailure failure) {
                    if (finished) return;
                    fail("RAW capture request failed (reason " + failure.getReason() +
                            ", wasImageCaptured=" + failure.wasImageCaptured() + ").");
                }
            }, cameraHandler);
            cameraHandler.postDelayed(() -> {
                if (!finished && capturePending && token == captureToken) {
                    fail("Timed out waiting for the RAW image and capture metadata. No incomplete DNG was written.");
                }
            }, 15000);
        } catch (CameraAccessException | IllegalStateException e) {
            fail("Could not submit RAW capture request: " + describe(e));
        }
    }

    private void onImageAvailable(ImageReader reader) {
        Image image = null;
        try {
            image = reader.acquireNextImage();
            if (image == null) return;
            if (finished) { image.close(); return; }
            long timestamp = image.getTimestamp();
            images.put(timestamp, image);
            pairAvailable(timestamp);
        } catch (Exception e) {
            if (image != null) image.close();
            fail("Could not acquire RAW image: " + describe(e));
        }
    }

    private void pairAvailable(long timestamp) {
        if (finished) {
            Image stale = images.remove(timestamp);
            results.remove(timestamp);
            if (stale != null) stale.close();
            return;
        }
        TotalCaptureResult result = results.get(timestamp);
        Image image = images.get(timestamp);
        if (result == null || image == null) return;
        results.remove(timestamp);
        images.remove(timestamp);
        capturePending = false;
        if (meteringPending) {
            meteringPending = false;
            meteringResult = result;
            image.close();
            configureLockedCapture();
            postStatus("Exposure/focus baseline acquired. Capturing " + requestedFrames + " DNG frames…");
            captureNext();
            return;
        }
        final int frameNumber = completedFrames + 1;
        final String filename = filePrefix + String.format(Locale.US, "_%02d.dng", frameNumber);
        postStatus("Writing DNG " + frameNumber + "/" + requestedFrames + "…");
        try {
            writer.execute(() -> {
            String detail;
            try {
                writeDng(filename, result, image);
                detail = describeFrame(frameNumber, result, filename);
                mainHandler.post(() -> {
                    if (finished) return;
                    completedFrames++;
                    diagnostics.add(detail);
                    listener.onProgress(completedFrames, requestedFrames, detail);
                    if (completedFrames >= requestedFrames) {
                        finished = true;
                        listener.onComplete(new ArrayList<>(diagnostics));
                        cleanup();
                    } else if (cameraHandler != null) {
                        cameraHandler.post(this::captureNext);
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> fail("DNG frame " + frameNumber + " could not be saved: " + describe(e)));
            }
            });
        } catch (RuntimeException rejected) {
            image.close();
            fail("DNG writer was no longer available: " + describe(rejected));
        }
    }

    private void configureLockedCapture() {
        try {
            boolean manualSensor = hasCapability(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR);
            Long exposure = meteringResult.get(android.hardware.camera2.CaptureResult.SENSOR_EXPOSURE_TIME);
            Integer iso = meteringResult.get(android.hardware.camera2.CaptureResult.SENSOR_SENSITIVITY);
            if (manualSensor && exposure != null && iso != null
                    && supports(CaptureRequest.CONTROL_AE_MODE)
                    && supports(CaptureRequest.SENSOR_EXPOSURE_TIME)
                    && supports(CaptureRequest.SENSOR_SENSITIVITY)) {
                requestBuilder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF);
                requestBuilder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposure);
                requestBuilder.set(CaptureRequest.SENSOR_SENSITIVITY, iso);
            } else {
                if (supports(CaptureRequest.CONTROL_AE_LOCK)
                        && Boolean.TRUE.equals(characteristics.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE))) {
                    requestBuilder.set(CaptureRequest.CONTROL_AE_LOCK, true);
                }
            }

            Float focusDistance = meteringResult.get(android.hardware.camera2.CaptureResult.LENS_FOCUS_DISTANCE);
            if (focusDistance != null && supports(CaptureRequest.LENS_FOCUS_DISTANCE)
                    && supports(CaptureRequest.CONTROL_AF_MODE)) {
                requestBuilder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF);
                requestBuilder.set(CaptureRequest.LENS_FOCUS_DISTANCE, focusDistance);
            }

            if (supports(CaptureRequest.CONTROL_AWB_LOCK)
                    && Boolean.TRUE.equals(characteristics.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE))) {
                requestBuilder.set(CaptureRequest.CONTROL_AWB_LOCK, true);
            }
        } catch (Exception e) {
            diagnostics.add("Locking note: " + describe(e));
        }
    }

    private void writeDng(String filename, TotalCaptureResult result, Image image) throws Exception {
        ContentResolver resolver = activity.getContentResolver();
        Uri file = null;
        try {
            String documentId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId);
            file = DocumentsContract.createDocument(resolver, parent, "image/x-adobe-dng", filename);
            if (file == null) throw new IllegalStateException("The selected folder provider did not create a DNG file.");
            try (OutputStream output = resolver.openOutputStream(file, "w");
                 DngCreator creator = new DngCreator(characteristics, result)) {
                if (output == null) throw new IllegalStateException("Could not open the new DNG file for writing.");
                creator.writeImage(output, image);
                output.flush();
            }
        } catch (Exception e) {
            if (file != null) {
                try { DocumentsContract.deleteDocument(resolver, file); } catch (Exception ignored) {}
            }
            throw e;
        } finally {
            image.close();
        }
    }

    private String describeFrame(int frame, TotalCaptureResult result, String filename) {
        Long exposure = result.get(android.hardware.camera2.CaptureResult.SENSOR_EXPOSURE_TIME);
        Integer iso = result.get(android.hardware.camera2.CaptureResult.SENSOR_SENSITIVITY);
        Float focus = result.get(android.hardware.camera2.CaptureResult.LENS_FOCUS_DISTANCE);
        Long timestamp = result.get(android.hardware.camera2.CaptureResult.SENSOR_TIMESTAMP);
        Long frameDuration = result.get(android.hardware.camera2.CaptureResult.SENSOR_FRAME_DURATION);
        Integer aeState = result.get(android.hardware.camera2.CaptureResult.CONTROL_AE_STATE);
        Integer awbState = result.get(android.hardware.camera2.CaptureResult.CONTROL_AWB_STATE);
        Integer ois = result.get(android.hardware.camera2.CaptureResult.LENS_OPTICAL_STABILIZATION_MODE);
        return String.format(Locale.US,
                "Frame %02d: %s | exposure=%s ns | ISO=%s | focus=%s diopters | frameDuration=%s ns | AE=%s | AWB=%s | OIS=%s | timestamp=%s",
                frame, filename, value(exposure), value(iso), value(focus), value(frameDuration),
                value(aeState), value(awbState), value(ois), value(timestamp));
    }

    private boolean supports(CaptureRequest.Key<?> key) {
        List<CaptureRequest.Key<?>> keys = characteristics.getAvailableCaptureRequestKeys();
        return keys != null && keys.contains(key);
    }

    private boolean hasCapability(int capability) {
        return contains(characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES), capability);
    }

    private static boolean contains(int[] values, int target) {
        if (values == null) return false;
        for (int value : values) if (value == target) return true;
        return false;
    }

    private static Size largest(Size[] sizes) {
        Size best = sizes[0];
        for (Size size : sizes) {
            if ((long) size.getWidth() * size.getHeight() > (long) best.getWidth() * best.getHeight()) best = size;
        }
        return best;
    }

    private static String value(Object value) { return value == null ? "n/a" : String.valueOf(value); }

    private static String describe(Exception e) {
        return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }

    private static String cameraError(int error) {
        switch (error) {
            case CameraDevice.StateCallback.ERROR_CAMERA_IN_USE: return "camera in use";
            case CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE: return "maximum cameras in use";
            case CameraDevice.StateCallback.ERROR_CAMERA_DISABLED: return "camera disabled";
            case CameraDevice.StateCallback.ERROR_CAMERA_DEVICE: return "camera device failure";
            case CameraDevice.StateCallback.ERROR_CAMERA_SERVICE: return "camera service failure";
            default: return "unknown (" + error + ")";
        }
    }

    private void postStatus(String message) {
        mainHandler.post(() -> {
            if (!activity.isFinishing() && !activity.isDestroyed()) {
                listener.onStatus(message);
            }
        });
    }

    private void fail(String message) {
        if (finished) return;
        finished = true;
        mainHandler.post(() -> listener.onError(message));
        cleanup();
    }

    void close() {
        if (!finished) finished = true;
        cleanup();
    }

    private void cleanup() {
        if (cleaned) return;
        cleaned = true;
        Runnable releaseCameraResources = () -> {
            for (Image image : images.values()) {
                try { image.close(); } catch (Exception ignored) {}
            }
            images.clear();
            results.clear();
            if (session != null) { try { session.close(); } catch (Exception ignored) {} session = null; }
            if (camera != null) { try { camera.close(); } catch (Exception ignored) {} camera = null; }
            if (imageReader != null) { try { imageReader.close(); } catch (Exception ignored) {} imageReader = null; }
            if (cameraThread != null) {
                cameraThread.quitSafely();
                cameraThread = null;
            }
        };
        Handler handler = cameraHandler;
        if (handler != null && Looper.myLooper() != handler.getLooper()) {
            if (!handler.post(releaseCameraResources)) releaseCameraResources.run();
        } else {
            releaseCameraResources.run();
        }
        writer.shutdown();
    }
}
