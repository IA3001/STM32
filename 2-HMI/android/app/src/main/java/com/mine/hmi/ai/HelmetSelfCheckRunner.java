package com.mine.hmi.ai;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
public final class HelmetSelfCheckRunner {
    public interface Callback {
        void onStart(String label);
        void onResult(Bitmap image, List<Detection> detections, HelmetDecisionEngine.Result result, long elapsedMs, String label);
        void onError(String message);
    }
    private final Context context;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean cancelled = false;
    public HelmetSelfCheckRunner(Context context) {
        this.context = context.getApplicationContext();
    }
    public void run(final String assetName, final String label, final float threshold, final Callback callback) {
        cancelled = false;
        main.post(new Runnable() {
            @Override public void run() { callback.onStart(label); }
        });
        executor.execute(new Runnable() {
            @Override
            public void run() {
                long t0 = System.currentTimeMillis();
                HelmetDetector detector = null;
                Bitmap bitmap = null;
                try {
                    try (InputStream in = context.getAssets().open(assetName)) {
                        bitmap = BitmapFactory.decodeStream(in);
                    }
                    if (bitmap == null) throw new IllegalStateException("样图解码失败");
                    detector = HelmetDetector.create(context);
                    List<Detection> dets = detector.detect(bitmap, threshold, 0.45f);
                    HelmetDecisionEngine.Result result = new HelmetDecisionEngine(1)
                            .evaluate(dets, bitmap.getWidth(), bitmap.getHeight(), true);
                    final Bitmap outBitmap = bitmap;
                    final long elapsed = System.currentTimeMillis() - t0;
                    if (cancelled) return;
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            callback.onResult(outBitmap, dets, result, elapsed, label);
                        }
                    });
                } catch (final Exception e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!cancelled) callback.onError("样图自检失败：" + e.getMessage());
                        }
                    });
                } finally {
                    if (detector != null) detector.close();
                }
            }
        });
    }
    public void cancel() {
        cancelled = true;
    }
    public void close() {
        cancelled = true;
        executor.shutdownNow();
    }
}
