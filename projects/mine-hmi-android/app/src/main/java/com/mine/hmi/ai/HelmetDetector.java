package com.mine.hmi.ai;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

public final class HelmetDetector implements AutoCloseable {
    public static final String[] LABELS = {"helmet", "head", "person"};
    public static final String ASSET_NAME = "helmet3_trained.onnx";
    private static final int SIZE = 320;
    private static final int PAD_COLOR = 114;

    private final OrtEnvironment env;
    private final OrtSession session;
    private final String inputName;
    private final Bitmap letterbox = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
    private final int[] pixels = new int[SIZE * SIZE];
    private final float[] input = new float[3 * SIZE * SIZE];
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);

    private float scale = 1f;
    private float padX = 0f;
    private float padY = 0f;

    public static HelmetDetector create(Context context) throws Exception {
        byte[] bytes = readAsset(context, ASSET_NAME);
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions options = new OrtSession.SessionOptions();
        options.setIntraOpNumThreads(Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors())));
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
        OrtSession session = env.createSession(bytes, options);
        return new HelmetDetector(env, session);
    }

    private HelmetDetector(OrtEnvironment env, OrtSession session) {
        this.env = env;
        this.session = session;
        this.inputName = session.getInputNames().iterator().next();
    }

    public List<Detection> detect(Bitmap source, float confidenceThreshold, float iouThreshold) throws Exception {
        preprocess(source);
        OnnxTensor tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(input),
                new long[]{1, 3, SIZE, SIZE});
        List<Detection> raw = new ArrayList<>();
        try (OrtSession.Result result = session.run(Collections.singletonMap(inputName, tensor))) {
            float[][][] output = (float[][][]) result.get(0).getValue();
            collectCandidates(output[0], confidenceThreshold, raw);
        } finally {
            tensor.close();
        }
        return nms(raw, iouThreshold);
    }

    private void preprocess(Bitmap source) {
        int w = source.getWidth();
        int h = source.getHeight();
        scale = Math.min(SIZE / (float) w, SIZE / (float) h);
        int nw = Math.max(1, Math.round(w * scale));
        int nh = Math.max(1, Math.round(h * scale));
        padX = (SIZE - nw) * 0.5f;
        padY = (SIZE - nh) * 0.5f;

        Canvas canvas = new Canvas(letterbox);
        canvas.drawColor(Color.rgb(PAD_COLOR, PAD_COLOR, PAD_COLOR));
        canvas.drawBitmap(source, null, new RectF(padX, padY, padX + nw, padY + nh), paint);
        letterbox.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE);

        int plane = SIZE * SIZE;
        for (int i = 0; i < pixels.length; i++) {
            int c = pixels[i];
            input[i] = ((c >> 16) & 0xFF) / 255f;
            input[plane + i] = ((c >> 8) & 0xFF) / 255f;
            input[2 * plane + i] = (c & 0xFF) / 255f;
        }
    }

    private void collectCandidates(float[][] output, float threshold, List<Detection> target) {
        if (output.length < 5) return;
        int classCount = Math.min(LABELS.length, output.length - 4);
        int anchors = output[0].length;
        for (int i = 0; i < anchors; i++) {
            int bestClass = -1;
            float bestScore = 0f;
            for (int c = 0; c < classCount; c++) {
                float score = output[4 + c][i];
                if (score > bestScore) {
                    bestScore = score;
                    bestClass = c;
                }
            }
            if (bestClass < 0 || bestScore < threshold) continue;

            float cx = output[0][i];
            float cy = output[1][i];
            float bw = output[2][i];
            float bh = output[3][i];
            float x1 = (cx - bw * 0.5f - padX) / scale;
            float y1 = (cy - bh * 0.5f - padY) / scale;
            float x2 = (cx + bw * 0.5f - padX) / scale;
            float y2 = (cy + bh * 0.5f - padY) / scale;
            target.add(new Detection(bestClass, LABELS[bestClass], bestScore, x1, y1, x2, y2));
        }
    }

    private List<Detection> nms(List<Detection> candidates, float iouThreshold) {
        List<Detection> sorted = new ArrayList<>(candidates);
        Collections.sort(sorted, new Comparator<Detection>() {
            @Override
            public int compare(Detection a, Detection b) {
                return Float.compare(b.confidence, a.confidence);
            }
        });
        List<Detection> kept = new ArrayList<>();
        for (Detection candidate : sorted) {
            boolean overlap = false;
            for (Detection existing : kept) {
                if (existing.classId == candidate.classId && iou(existing, candidate) > iouThreshold) {
                    overlap = true;
                    break;
                }
            }
            if (!overlap) kept.add(candidate);
        }
        return kept;
    }

    private static float iou(Detection a, Detection b) {
        float x1 = Math.max(a.x1, b.x1);
        float y1 = Math.max(a.y1, b.y1);
        float x2 = Math.min(a.x2, b.x2);
        float y2 = Math.min(a.y2, b.y2);
        float inter = Math.max(0f, x2 - x1) * Math.max(0f, y2 - y1);
        float union = a.area() + b.area() - inter;
        return union <= 0f ? 0f : inter / union;
    }

    private static byte[] readAsset(Context context, String name) throws Exception {
        try (InputStream in = context.getAssets().open(name);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = in.read(buffer)) > 0) {
                out.write(buffer, 0, count);
            }
            return out.toByteArray();
        }
    }

    @Override
    public void close() {
        try {
            session.close();
        } catch (Exception ignored) {
        }
        letterbox.recycle();
    }
}
