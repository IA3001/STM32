// 第二组车外识别 · Smart-Mining-Truck-HMI 6500375
package com.miningtruck.experiment.hmi.vision;

import com.miningtruck.experiment.hmi.vision.ExteriorAlerts.Box;
import java.util.List;

/** 单帧证据，连续确认和冷却在 VisionPipeline 统一处理。 */
final class ExteriorHelmet {
    static final String WORN = "WORN";
    static final String SUSPECTED_NO_HELMET = "SUSPECTED_NO_HELMET";
    static final String UNKNOWN = "UNKNOWN";

    static String decide(boolean fixedSinglePerson, int width, int height, List<Box> boxes) {
        Box person = null, head = null, helmet = null;
        for (Box box : boxes) {
            if (box == null || box.label == null) return UNKNOWN;
            if (box.confidence < 0.30f) continue;
            if (!("person".equals(box.label) || "head".equals(box.label)
                    || "helmet".equals(box.label))) continue;
            // 边缘截断、无效坐标或同类多个目标均无法可靠配对。
            if (!(box.confidence <= 1f && box.x1 > 2 && box.y1 > 2
                    && box.x2 < width - 2 && box.y2 < height - 2
                    && box.x1 < box.x2 && box.y1 < box.y2)) return UNKNOWN;
            switch (box.label) {
                case "person":
                    if (person != null) return UNKNOWN;
                    person = box;
                    break;
                case "head":
                    if (head != null) return UNKNOWN;
                    head = box;
                    break;
                case "helmet":
                    if (helmet != null) return UNKNOWN;
                    helmet = box;
                    break;
            }
        }
        if (helmet == null) {
            if (head == null || (person == null && head.y2 - head.y1 < 12)) return UNKNOWN;
            return SUSPECTED_NO_HELMET;
        }
        if (head != null && coversHead(helmet, head)) return WORN;
        if (person == null) {
            if (head != null) return SUSPECTED_NO_HELMET;
            return fixedSinglePerson && centerY(helmet) <= height * 0.5f ? WORN : UNKNOWN;
        }
        float margin = (person.x2 - person.x1) * 0.10f;
        boolean onTop = centerX(helmet) >= person.x1 - margin
                && centerX(helmet) <= person.x2 + margin
                && centerY(helmet) <= person.y1 + (person.y2 - person.y1) * 0.35f;
        if (onTop) return head == null ? WORN : UNKNOWN;
        return head == null ? UNKNOWN : SUSPECTED_NO_HELMET;
    }

    private static float centerX(Box b) { return (b.x1 + b.x2) * 0.5f; }
    private static float centerY(Box b) { return (b.y1 + b.y2) * 0.5f; }

    private static boolean coversHead(Box hat, Box head) {
        float w = head.x2 - head.x1, h = head.y2 - head.y1;
        float overlap = Math.max(0f, Math.min(head.x2, hat.x2) - Math.max(head.x1, hat.x1))
                * Math.max(0f, Math.min(head.y2, hat.y2) - Math.max(head.y1, hat.y1));
        float union = w * h + (hat.x2 - hat.x1) * (hat.y2 - hat.y1) - overlap;
        if (overlap / union > 0.40f) return true;
        return centerX(hat) >= head.x1 - w * 0.25f && centerX(hat) <= head.x2 + w * 0.25f
                && centerY(hat) >= head.y1 - h * 0.25f && centerY(hat) <= head.y2 + h * 0.25f;
    }
}
