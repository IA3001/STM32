package com.mine.hmi.ai;

public final class Detection {
    public final int classId;
    public final String label;
    public final float confidence;
    public final float x1;
    public final float y1;
    public final float x2;
    public final float y2;

    public Detection(int classId, String label, float confidence,
                     float x1, float y1, float x2, float y2) {
        this.classId = classId;
        this.label = label;
        this.confidence = confidence;
        this.x1 = x1;
        this.y1 = y1;
        this.x2 = x2;
        this.y2 = y2;
    }

    public float centerX() {
        return (x1 + x2) * 0.5f;
    }

    public float centerY() {
        return (y1 + y2) * 0.5f;
    }

    public float area() {
        return Math.max(0f, x2 - x1) * Math.max(0f, y2 - y1);
    }
}
