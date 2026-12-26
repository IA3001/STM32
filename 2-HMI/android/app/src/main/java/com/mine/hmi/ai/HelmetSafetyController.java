package com.mine.hmi.ai;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.util.Size;
import androidx.annotation.NonNull;
import androidx.camera.core.AspectRatio;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.LifecycleOwner;
import com.google.common.util.concurrent.ListenableFuture;
import com.mine.hmi.ui.OverlayView;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
public final class HelmetSafetyController implements ImageAnalysis.Analyzer {
    public interface Listener {
        void onModelStatus(String text, boolean ready);
        void onCameraStatus(String text, boolean connected);
        void onVerdict(HelmetDecisionEngine.Result result);
        void onFps(float fps);
        void onError(String message);
    }
    private final Context context;
    private final LifecycleOwner owner;
    private final PreviewView previewView;
    private final OverlayView overlayView;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService analysisExecutor = Executors.newSingleThreadExecutor();
    private final HelmetDecisionEngine engine = new HelmetDecisionEngine(3);
    private HelmetDetector detector;
    private ProcessCameraProvider cameraProvider;
    private volatile boolean running = false;
    private volatile boolean detectionEnabled = true;
    private volatile boolean lensBack = true;
    private volatile float confidenceThreshold = 0.45f;
    private boolean loadingModel = false;
    private boolean released = false;
    private int bindGeneration = 0;
    private long lastInferenceAt = 0L;
    private long fpsWindowStart = System.currentTimeMillis();
    private int inferenceCount = 0;
    private long lastFrameErrorAt = 0L;
    public HelmetSafetyController(Context context, LifecycleOwner owner, PreviewView previewView, OverlayView overlayView, Listener listener) {
        this.context = context;
        this.owner = owner;
        this.previewView = previewView;
        this.overlayView = overlayView;
        this.listener = listener;
        previewView.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
        previewView.setScaleType(PreviewView.ScaleType.FIT_CENTER);
    }
    public void start() {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (released || running) return;
                running = true;
                if (detector != null) {
                    listener.onModelStatus("模型已就绪 · " + HelmetDetector.ASSET_NAME, true);
                    bindCamera();
                } else {
                    ensureModelAndBind();
                }
            }
        });
    }
    public void stopCamera() {
        running = false;
        bindGeneration++;
        main.post(new Runnable() {
            @Override
            public void run() {
                if (cameraProvider != null) cameraProvider.unbindAll();
                overlayView.clearBoxes();
                listener.onCameraStatus("摄像头已暂停", false);
            }
        });
    }
    public void setDetectionEnabled(boolean enabled) {
        detectionEnabled = enabled;
        engine.reset();
        overlayView.clearBoxes();
        listener.onVerdict(engine.disabledResult());
        if (running) bindCamera();
        else if (enabled) start();
    }
    public void setLensBack(boolean back) {
        if (lensBack == back) return;
        lensBack = back;
        engine.reset();
        overlayView.clearBoxes();
        if (running) bindCamera();
    }
    public boolean isLensBack() {
        return lensBack;
    }
    public void setConfidenceThreshold(float threshold) {
        confidenceThreshold = threshold;
        engine.reset();
    }
    private void ensureModelAndBind() {
        if (loadingModel) return;
        loadingModel = true;
        listener.onModelStatus("模型加载中… " + HelmetDetector.ASSET_NAME, false);
        analysisExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final HelmetDetector loaded = HelmetDetector.create(context);
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            loadingModel = false;
                            if (released) {
                                loaded.close();
                                return;
                            }
                            detector = loaded;
                            listener.onModelStatus("模型已就绪 · " + HelmetDetector.ASSET_NAME + "（320×320）", true);
                            if (running) bindCamera();
                        }
                    });
                } catch (final Exception e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            loadingModel = false;
                            listener.onModelStatus("模型加载失败", false);
                            listener.onError("ONNX 加载失败：" + e.getMessage());
                            if (running) bindCamera();
                        }
                    });
                }
            }
        });
    }
    private void bindCamera() {
        if (!running || released) return;
        final int generation = ++bindGeneration;
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(context);
        future.addListener(new Runnable() {
            @Override
            public void run() {
                if (!running || released || generation != bindGeneration) return;
                try {
                    cameraProvider = future.get();
                    Preview preview = new Preview.Builder().setTargetAspectRatio(AspectRatio.RATIO_4_3).build();
                    preview.setSurfaceProvider(previewView.getSurfaceProvider());
                    CameraSelector selector = lensBack ? CameraSelector.DEFAULT_BACK_CAMERA : CameraSelector.DEFAULT_FRONT_CAMERA;
                    cameraProvider.unbindAll();
                    if (detectionEnabled && detector != null) {
                        ImageAnalysis analysis = new ImageAnalysis.Builder()
                                .setTargetResolution(new Size(640, 480))
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                                .build();
                        analysis.setAnalyzer(analysisExecutor, HelmetSafetyController.this);
                        cameraProvider.bindToLifecycle(owner, selector, preview, analysis);
                    } else {
                        cameraProvider.bindToLifecycle(owner, selector, preview);
                    }
                    listener.onCameraStatus((lensBack ? "后置镜头" : "前置镜头") + " · 预览运行中", true);
                    if (detectionEnabled && detector != null) listener.onModelStatus("模型运行中 · " + HelmetDetector.ASSET_NAME, true);
                    else if (!detectionEnabled) listener.onModelStatus("模型已加载 · 检测开关关闭", false);
                } catch (Exception e) {
                    listener.onCameraStatus("摄像头启动失败", false);
                    listener.onError("摄像头错误：" + e.getMessage());
                }
            }
        }, ContextCompat.getMainExecutor(context));
    }
    @Override
    public void analyze(@NonNull ImageProxy image) {
        Bitmap base = null;
        Bitmap rotated = null;
        try {
            if (!running || !detectionEnabled || detector == null) return;
            long now = System.currentTimeMillis();
            if (now - lastInferenceAt < 180L) return;
            lastInferenceAt = now;
            base = toBitmap(image);
            if (base == null) return;
            Matrix matrix = new Matrix();
            matrix.postRotate(image.getImageInfo().getRotationDegrees());
            if (!lensBack) matrix.postScale(-1f, 1f);
            rotated = Bitmap.createBitmap(base, 0, 0, base.getWidth(), base.getHeight(), matrix, true);
            Bitmap frame = rotated != null ? rotated : base;
            List<Detection> items = detector.detect(frame, confidenceThreshold, 0.45f);
            final HelmetDecisionEngine.Result result = engine.evaluate(items, frame.getWidth(), frame.getHeight(), true);
            overlayView.setFrame(items, frame.getWidth(), frame.getHeight());
            main.post(new Runnable() {
                @Override
                public void run() {
                    listener.onVerdict(result);
                }
            });
            inferenceCount++;
            long windowMs = now - fpsWindowStart;
            if (windowMs >= 1000L) {
                final float fps = inferenceCount * 1000f / windowMs;
                inferenceCount = 0;
                fpsWindowStart = now;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        listener.onFps(fps);
                    }
                });
            }
        } catch (final Exception e) {
            long now = System.currentTimeMillis();
            if (now - lastFrameErrorAt > 4000L) {
                lastFrameErrorAt = now;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        listener.onError("推理异常：" + e.getMessage());
                    }
                });
            }
        } finally {
            if (rotated != null && rotated != base) rotated.recycle();
            if (base != null) base.recycle();
            image.close();
        }
    }
    private static Bitmap toBitmap(ImageProxy image) {
        if (image.getFormat() != PixelFormat.RGBA_8888) return null;
        ImageProxy.PlaneProxy plane = image.getPlanes()[0];
        ByteBuffer buffer = plane.getBuffer();
        int w = image.getWidth();
        int h = image.getHeight();
        int rowStride = plane.getRowStride();
        int expectedRow = w * 4;
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        if (rowStride == expectedRow) {
            buffer.rewind();
            bitmap.copyPixelsFromBuffer(buffer);
            return bitmap;
        }
        byte[] all = new byte[w * h * 4];
        byte[] row = new byte[Math.max(expectedRow, rowStride)];
        for (int y = 0; y < h; y++) {
            buffer.position(y * rowStride);
            int remaining = Math.min(expectedRow, buffer.remaining());
            buffer.get(row, 0, remaining);
            System.arraycopy(row, 0, all, y * expectedRow, expectedRow);
        }
        bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(all));
        return bitmap;
    }
    public void release() {
        if (released) return;
        released = true;
        running = false;
        main.post(new Runnable() {
            @Override
            public void run() {
                if (cameraProvider != null) cameraProvider.unbindAll();
            }
        });
        analysisExecutor.execute(new Runnable() {
            @Override
            public void run() {
                if (detector != null) detector.close();
            }
        });
        analysisExecutor.shutdown();
    }
}
