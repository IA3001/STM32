package com.mine.hmi.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import com.mine.hmi.ai.Detection;
import com.mine.hmi.ai.HelmetDecisionEngine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public class OverlayView extends View {
    private final Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint roiPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private volatile List<Detection> detections = Collections.emptyList();
    private volatile int sourceWidth = 1;
    private volatile int sourceHeight = 1;
    private volatile long updatedAt = 0L;

    public OverlayView(Context context) {
        this(context, null);
    }

    public OverlayView(Context context, AttributeSet attrs) {
        super(context, attrs);
        boxPaint.setStyle(Paint.Style.STROKE);
        boxPaint.setStrokeWidth(3f);
        textPaint.setColor(Color.rgb(17, 22, 21));
        textPaint.setTextSize(24f);
        textPaint.setFakeBoldText(true);
        labelBg.setStyle(Paint.Style.FILL);
        roiPaint.setColor(Color.rgb(229, 170, 60));
        roiPaint.setStyle(Paint.Style.STROKE);
        roiPaint.setStrokeWidth(2.5f);
        roiPaint.setPathEffect(new DashPathEffect(new float[]{14f, 10f}, 0f));
    }

    public void setFrame(List<Detection> items, int width, int height) {
        detections = new ArrayList<>(items);
        sourceWidth = Math.max(1, width);
        sourceHeight = Math.max(1, height);
        updatedAt = System.currentTimeMillis();
        postInvalidate();
    }

    public void clearBoxes() {
        detections = Collections.emptyList();
        updatedAt = 0L;
        postInvalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float scale = Math.min(getWidth() / (float) sourceWidth, getHeight() / (float) sourceHeight);
        float drawW = sourceWidth * scale;
        float drawH = sourceHeight * scale;
        float left = (getWidth() - drawW) * 0.5f;
        float top = (getHeight() - drawH) * 0.5f;
        RectF roi = new RectF(
                left + drawW * HelmetDecisionEngine.ROI_LEFT,
                top + drawH * HelmetDecisionEngine.ROI_TOP,
                left + drawW * HelmetDecisionEngine.ROI_RIGHT,
                top + drawH * HelmetDecisionEngine.ROI_BOTTOM);
        canvas.drawRect(roi, roiPaint);

        labelBg.setColor(Color.rgb(229, 170, 60));
        canvas.drawRoundRect(new RectF(roi.left, Math.max(4f, roi.top - 28f), roi.left + 120f, roi.top), 4f, 4f, labelBg);
        textPaint.setTextSize(20f);
        canvas.drawText("头部检查区", roi.left + 8f, Math.max(24f, roi.top - 7f), textPaint);

        if (System.currentTimeMillis() - updatedAt > 1500L) return;
        textPaint.setTextSize(23f);
        for (Detection d : detections) {
            float x1 = left + d.x1 * scale;
            float y1 = top + d.y1 * scale;
            float x2 = left + d.x2 * scale;
            float y2 = top + d.y2 * scale;
            float nx = d.centerX() / sourceWidth;
            float ny = d.centerY() / sourceHeight;
            boolean inRoi = nx >= HelmetDecisionEngine.ROI_LEFT && nx <= HelmetDecisionEngine.ROI_RIGHT
                    && ny >= HelmetDecisionEngine.ROI_TOP && ny <= HelmetDecisionEngine.ROI_BOTTOM;
            int color;
            if ("helmet".equals(d.label)) color = Color.rgb(57, 199, 142);
            else if ("head".equals(d.label)) color = Color.rgb(229, 170, 60);
            else color = Color.rgb(218, 225, 221);

            boxPaint.setColor(color);
            boxPaint.setAlpha(inRoi ? 255 : 115);
            canvas.drawRect(x1, y1, x2, y2, boxPaint);

            String label = String.format(Locale.CHINA, "%s %.0f%%", d.label, d.confidence * 100f);
            float textW = textPaint.measureText(label);
            float tagTop = Math.max(0f, y1 - 30f);
            labelBg.setColor(color);
            labelBg.setAlpha(inRoi ? 245 : 150);
            canvas.drawRoundRect(new RectF(x1, tagTop, x1 + textW + 14f, tagTop + 28f), 3f, 3f, labelBg);
            textPaint.setAlpha(inRoi ? 255 : 160);
            canvas.drawText(label, x1 + 7f, tagTop + 21f, textPaint);
        }
        boxPaint.setAlpha(255);
        textPaint.setAlpha(255);
    }
}
