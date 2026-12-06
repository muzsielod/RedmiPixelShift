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
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.util.Size;

import java.io.OutputStream;
import java.nio.ByteBuffer;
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

/** Sequential, exposure-locked Camera2 JPEG burst capture. */
final class JpegBurstCapture {
    interface Listener {
        void onStatus(String message);
        void onProgress(int completed, int requested, String detail);
        void onComplete(List<String> files);
        void onError(String message);
    }

    private final Activity activity;
    private final Uri folder;
    private final Listener listener;
    private final Float requestedFocusDiopters;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private final Map<Long, TotalCaptureResult> results = new HashMap<>();
    private final Map<Long, Image> images = new HashMap<>();
    private final List<String> saved = new ArrayList<>();
    private HandlerThread thread;
    private Handler cameraHandler;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private ImageReader reader;
    private CameraCharacteristics characteristics;
    private CaptureRequest.Builder request;
    private TotalCaptureResult metering;
    private Size size;
    private String cameraId;
    private String prefix;
    private int requested, completed;
    private boolean meteringPending, capturePending;
    private volatile boolean finished, cleaned;
    private long token;

    JpegBurstCapture(Activity activity, Uri folder, Listener listener) {
        this(activity, folder, listener, null);
    }

    JpegBurstCapture(Activity activity, Uri folder, Listener listener, Float focusDiopters) {
        this.activity = activity; this.folder = folder; this.listener = listener;
        this.requestedFocusDiopters = focusDiopters;
    }

    void start(int count) {
        if (count != 4 && count != 8) { fail("Choose 4 or 8 JPEG frames."); return; }
        requested = count;
        prefix = "RedmiPixelShift_JPEG_" +
                new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
        thread = new HandlerThread("RedmiPixelShift-JPEG-Camera");
        thread.start(); cameraHandler = new Handler(thread.getLooper());
        postStatus("Preparing processed JPEG burst…");
        try {
            CameraManager manager = (CameraManager) activity.getSystemService(Activity.CAMERA_SERVICE);
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics c = manager.getCameraCharacteristics(id);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK
                        && map != null && map.getOutputSizes(android.graphics.ImageFormat.JPEG) != null) {
                    cameraId = id; characteristics = c;
                    size = largest(map.getOutputSizes(android.graphics.ImageFormat.JPEG));
                    break;
                }
            }
            if (cameraId == null || size == null) { fail("No rear JPEG output stream is available."); return; }
            reader = ImageReader.newInstance(size.getWidth(), size.getHeight(),
                    android.graphics.ImageFormat.JPEG, 2);
            reader.setOnImageAvailableListener(this::onImage, cameraHandler);
            postStatus("Opening rear JPEG stream " + size.getWidth() + "×" + size.getHeight() + "…");
            manager.openCamera(cameraId, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice d) { if (finished) d.close(); else { camera=d; createSession(); } }
                @Override public void onDisconnected(CameraDevice d) { d.close(); fail("Camera disconnected."); }
                @Override public void onError(CameraDevice d, int error) { d.close(); fail("Camera open error: " + error); }
            }, cameraHandler);
        } catch (Exception e) { fail("JPEG capture initialization failed: " + describe(e)); }
    }

    private void createSession() {
        try {
            camera.createCaptureSession(Arrays.asList(reader.getSurface()), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession s) {
                    if (finished) { s.close(); return; }
                    session=s;
                    try {
                        request=camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
                        request.addTarget(reader.getSurface());
                        request.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
                        request.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
                        request.set(CaptureRequest.JPEG_ORIENTATION,
                                characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) == null ? 0
                                : characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION));
                        if (supports(CaptureRequest.CONTROL_AF_MODE))
                            request.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                        if (supports(CaptureRequest.CONTROL_AWB_MODE))
                            request.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO);
                        int[] ois=characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION);
                        if (contains(ois, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
                                && supports(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE))
                            request.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON);
                        meteringPending=true;
                        captureNext();
                        postStatus("Metering and focusing…");
                    } catch (Exception e) { fail("JPEG request configuration failed: " + describe(e)); }
                }
                @Override public void onConfigureFailed(CameraCaptureSession s) { fail("Could not configure JPEG capture session."); }
            }, cameraHandler);
        } catch (Exception e) { fail("Could not create JPEG session: " + describe(e)); }
    }

    private void captureNext() {
        if (finished || session==null || capturePending) return;
        capturePending=true; long current=++token;
        try {
            session.capture(request.build(), new CameraCaptureSession.CaptureCallback() {
                @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest r, TotalCaptureResult result) {
                    if (finished) return;
                    Long ts=result.get(android.hardware.camera2.CaptureResult.SENSOR_TIMESTAMP);
                    if (ts==null) { fail("Capture result has no sensor timestamp."); return; }
                    results.put(ts,result); pair(ts);
                }
                @Override public void onCaptureFailed(CameraCaptureSession s, CaptureRequest r, CaptureFailure f) {
                    fail("JPEG capture failed (reason " + f.getReason() + ").");
                }
            }, cameraHandler);
            cameraHandler.postDelayed(() -> {
                if (!finished && capturePending && token==current) fail("Timed out waiting for JPEG image.");
            }, 12000);
        } catch (CameraAccessException | IllegalStateException e) { fail("Could not submit JPEG capture: " + describe(e)); }
    }

    private void onImage(ImageReader source) {
        Image image=null;
        try {
            image=source.acquireNextImage();
            if (image==null) return;
            if (finished) { image.close(); return; }
            images.put(image.getTimestamp(),image); pair(image.getTimestamp());
        } catch (Exception e) { if (image!=null) image.close(); fail("Could not acquire JPEG: "+describe(e)); }
    }

    private void pair(long timestamp) {
        TotalCaptureResult result=results.get(timestamp); Image image=images.get(timestamp);
        if (result==null || image==null) return;
        results.remove(timestamp); images.remove(timestamp); capturePending=false;
        if (meteringPending) {
            meteringPending=false; metering=result; image.close(); lockExposure();
            postStatus("Exposure and white balance locked. Capturing " + requested + " JPEG frames…");
            captureNext(); return;
        }
        final int number=completed+1;
        final String filename=prefix+String.format(Locale.US,"_%02d.jpg",number);
        try {
            writer.execute(() -> {
                String detail;
                try {
                    ByteBuffer buffer=image.getPlanes()[0].getBuffer();
                    byte[] bytes=new byte[buffer.remaining()]; buffer.get(bytes);
                    writeJpeg(filename,bytes);
                    Long exposure=result.get(android.hardware.camera2.CaptureResult.SENSOR_EXPOSURE_TIME);
                    Integer iso=result.get(android.hardware.camera2.CaptureResult.SENSOR_SENSITIVITY);
                    Integer ois=result.get(android.hardware.camera2.CaptureResult.LENS_OPTICAL_STABILIZATION_MODE);
                    detail=filename+" | "+bytes.length+" bytes | exposure="+exposure+" ns | ISO="+iso+" | OIS="+ois;
                    image.close();
                    main.post(() -> {
                        if (finished) return;
                        completed++; saved.add(filename); listener.onProgress(completed,requested,detail);
                        if (completed>=requested) {
                            finished=true; listener.onComplete(new ArrayList<>(saved)); cleanup();
                        } else cameraHandler.post(this::captureNext);
                    });
                } catch (Exception e) { image.close(); main.post(() -> fail("Could not save "+filename+": "+describe(e))); }
            });
        } catch (RuntimeException e) { image.close(); fail("JPEG writer unavailable: "+describe(e)); }
    }

    private void lockExposure() {
        try {
            Long exposure=metering.get(android.hardware.camera2.CaptureResult.SENSOR_EXPOSURE_TIME);
            Integer iso=metering.get(android.hardware.camera2.CaptureResult.SENSOR_SENSITIVITY);
            if (exposure!=null && iso!=null && supports(CaptureRequest.CONTROL_AE_MODE)
                    && supports(CaptureRequest.SENSOR_EXPOSURE_TIME) && supports(CaptureRequest.SENSOR_SENSITIVITY)) {
                request.set(CaptureRequest.CONTROL_AE_MODE,CaptureRequest.CONTROL_AE_MODE_OFF);
                request.set(CaptureRequest.SENSOR_EXPOSURE_TIME,exposure);
                request.set(CaptureRequest.SENSOR_SENSITIVITY,iso);
            } else if (supports(CaptureRequest.CONTROL_AE_LOCK)
                    && Boolean.TRUE.equals(characteristics.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE))) {
                request.set(CaptureRequest.CONTROL_AE_LOCK,true);
            }
            Float focus=requestedFocusDiopters != null ? requestedFocusDiopters
                    : metering.get(android.hardware.camera2.CaptureResult.LENS_FOCUS_DISTANCE);
            if (focus!=null && supports(CaptureRequest.LENS_FOCUS_DISTANCE)) {
                request.set(CaptureRequest.CONTROL_AF_MODE,CaptureRequest.CONTROL_AF_MODE_OFF);
                request.set(CaptureRequest.LENS_FOCUS_DISTANCE,focus);
            }
            if (supports(CaptureRequest.CONTROL_AWB_LOCK)
                    && Boolean.TRUE.equals(characteristics.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE)))
                request.set(CaptureRequest.CONTROL_AWB_LOCK,true);
        } catch (Exception ignored) {}
    }

    private void writeJpeg(String name, byte[] bytes) throws Exception {
        ContentResolver resolver=activity.getContentResolver(); Uri file=null;
        try {
            String id=DocumentsContract.getTreeDocumentId(folder);
            Uri parent=DocumentsContract.buildDocumentUriUsingTree(folder,id);
            file=DocumentsContract.createDocument(resolver,parent,"image/jpeg",name);
            if (file==null) throw new IllegalStateException("Could not create JPEG file.");
            try (OutputStream out=resolver.openOutputStream(file,"w")) {
                if (out==null) throw new IllegalStateException("Could not open JPEG destination.");
                out.write(bytes); out.flush();
            }
        } catch (Exception e) {
            if (file!=null) try { DocumentsContract.deleteDocument(resolver,file); } catch (Exception ignored) {}
            throw e;
        }
    }

    private boolean supports(CaptureRequest.Key<?> key) {
        List<CaptureRequest.Key<?>> keys=characteristics.getAvailableCaptureRequestKeys();
        return keys!=null && keys.contains(key);
    }
    private static boolean contains(int[] values,int target) {
        if (values==null) return false; for(int v:values) if(v==target) return true; return false;
    }
    private static Size largest(Size[] sizes) {
        Size best=sizes[0]; for(Size s:sizes) if((long)s.getWidth()*s.getHeight()>(long)best.getWidth()*best.getHeight()) best=s; return best;
    }
    private void postStatus(String value) { main.post(() -> { if(!activity.isFinishing()) listener.onStatus(value); }); }
    private void fail(String message) {
        if (finished) return; finished=true; main.post(() -> listener.onError(message)); cleanup();
    }
    void close() { finished=true; cleanup(); }
    private void cleanup() {
        if(cleaned) return; cleaned=true;
        Runnable release=() -> {
            for(Image i:images.values()) try{i.close();}catch(Exception ignored){}
            images.clear(); results.clear();
            if(session!=null){session.close();session=null;}
            if(camera!=null){camera.close();camera=null;}
            if(reader!=null){reader.close();reader=null;}
            if(thread!=null){thread.quitSafely();thread=null;}
        };
        if(cameraHandler!=null && Looper.myLooper()!=cameraHandler.getLooper()) {
            if(!cameraHandler.post(release)) release.run();
        } else release.run();
        writer.shutdown();
    }
    private static String describe(Exception e) {
        return e.getClass().getSimpleName()+(e.getMessage()==null?"":": "+e.getMessage());
    }
}
