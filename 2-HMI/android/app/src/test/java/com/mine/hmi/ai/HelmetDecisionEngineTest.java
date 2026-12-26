package com.mine.hmi.ai;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

public class HelmetDecisionEngineTest {
    private static final int W = 640;
    private static final int H = 480;

    private static Detection box(String label, float cx, float cy, float conf) {
        return new Detection(0, label, conf, cx - 25, cy - 25, cx + 25, cy + 25);
    }

    @Test
    public void requiresThreeConsistentFramesBeforeEmittingHelmet() {
        HelmetDecisionEngine engine = new HelmetDecisionEngine();
        List<Detection> helmet = Collections.singletonList(box("helmet", 320, 210, 0.88f));
        assertEquals(HelmetDecisionEngine.NO_TARGET, engine.evaluate(helmet, W, H, true).verdict);
        assertEquals(HelmetDecisionEngine.NO_TARGET, engine.evaluate(helmet, W, H, true).verdict);
        HelmetDecisionEngine.Result third = engine.evaluate(helmet, W, H, true);
        assertEquals(HelmetDecisionEngine.WORN, third.verdict);
        assertTrue(third.eventGenerated);
        assertFalse(engine.evaluate(helmet, W, H, true).eventGenerated);
    }

    @Test
    public void detectsSingleHeadWithoutHelmetAsSuspected() {
        HelmetDecisionEngine engine = new HelmetDecisionEngine();
        List<Detection> head = Collections.singletonList(box("head", 320, 210, 0.8f));
        engine.evaluate(head, W, H, true);
        engine.evaluate(head, W, H, true);
        HelmetDecisionEngine.Result r = engine.evaluate(head, W, H, true);
        assertEquals(HelmetDecisionEngine.SUSPECTED_NO_HELMET, r.verdict);
        assertTrue(r.stable);
    }

    @Test
    public void ignoresBoxesOutsideInspectionRoi() {
        HelmetDecisionEngine engine = new HelmetDecisionEngine();
        List<Detection> outside = Collections.singletonList(box("head", 20, 20, 0.9f));
        for (int i = 0; i < 4; i++) {
            assertEquals(HelmetDecisionEngine.NO_TARGET, engine.evaluate(outside, W, H, true).verdict);
        }
    }

    @Test
    public void conflictingOrMultipleTargetsBecomeUnknown() {
        HelmetDecisionEngine engine = new HelmetDecisionEngine();
        List<Detection> conflict = Arrays.asList(box("helmet", 310, 210, 0.85f), box("head", 340, 220, 0.8f));
        for (int i = 0; i < 3; i++) engine.evaluate(conflict, W, H, true);
        assertEquals(HelmetDecisionEngine.UNKNOWN, engine.evaluate(conflict, W, H, true).verdict);
    }

    @Test
    public void disablingResetsStateAndClearsNotificationLatch() {
        HelmetDecisionEngine engine = new HelmetDecisionEngine();
        List<Detection> head = Collections.singletonList(box("head", 320, 210, 0.8f));
        for (int i = 0; i < 3; i++) engine.evaluate(head, W, H, true);
        assertEquals(HelmetDecisionEngine.DISABLED, engine.evaluate(head, W, H, false).verdict);
        engine.evaluate(head, W, H, true);
        engine.evaluate(head, W, H, true);
        assertTrue(engine.evaluate(head, W, H, true).eventGenerated);
    }
}
