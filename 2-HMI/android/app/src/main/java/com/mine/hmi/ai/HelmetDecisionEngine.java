package com.mine.hmi.ai;

import java.util.List;

/**
 * Fixed inspection ROI, conflict check and consecutive-sample debounce.
 * Helmet advice is independent from lane occupancy and vehicle departure permission.
 */
public final class HelmetDecisionEngine {
    public static final String NO_TARGET = "NO_TARGET";
    public static final String WORN = "WORN";
    public static final String SUSPECTED_NO_HELMET = "SUSPECTED_NO_HELMET";
    public static final String UNKNOWN = "UNKNOWN";
    public static final String DISABLED = "DISABLED";

    public static final float ROI_LEFT = 0.22f;
    public static final float ROI_TOP = 0.12f;
    public static final float ROI_RIGHT = 0.78f;
    public static final float ROI_BOTTOM = 0.88f;

    private final int stableFramesRequired;
    private String candidate = NO_TARGET;
    private int candidateFrames = 0;
    private String stableVerdict = NO_TARGET;
    private String lastEmittedVerdict = "";

    public HelmetDecisionEngine() {
        this(3);
    }

    public HelmetDecisionEngine(int stableFramesRequired) {
        this.stableFramesRequired = Math.max(1, stableFramesRequired);
    }

    public void reset() {
        candidate = NO_TARGET;
        candidateFrames = 0;
        stableVerdict = NO_TARGET;
        lastEmittedVerdict = "";
    }

    public Result disabledResult() {
        return new Result(DISABLED, 0, 0, 0f, false, false);
    }

    public Result evaluate(List<Detection> detections, int width, int height, boolean enabled) {
        if (!enabled) {
            reset();
            return disabledResult();
        }

        int helmets = 0;
        int heads = 0;
        float bestConfidence = 0f;
        if (width > 0 && height > 0 && detections != null) {
            for (Detection d : detections) {
                if (d == null) continue;
                float nx = d.centerX() / width;
                float ny = d.centerY() / height;
                if (nx < ROI_LEFT || nx > ROI_RIGHT || ny < ROI_TOP || ny > ROI_BOTTOM) continue;
                if ("helmet".equals(d.label)) {
                    helmets++;
                    bestConfidence = Math.max(bestConfidence, d.confidence);
                } else if ("head".equals(d.label)) {
                    heads++;
                    bestConfidence = Math.max(bestConfidence, d.confidence);
                }
            }
        }

        String nextCandidate;
        if (helmets == 1 && heads == 0) {
            nextCandidate = WORN;
        } else if (heads == 1 && helmets == 0) {
            nextCandidate = SUSPECTED_NO_HELMET;
        } else if (helmets == 0 && heads == 0) {
            nextCandidate = NO_TARGET;
        } else {
            nextCandidate = UNKNOWN;
        }

        if (nextCandidate.equals(candidate)) {
            candidateFrames++;
        } else {
            candidate = nextCandidate;
            candidateFrames = 1;
        }

        if (candidateFrames >= stableFramesRequired) {
            stableVerdict = candidate;
        }

        boolean stableNow = stableVerdict.equals(candidate) && candidateFrames >= stableFramesRequired;
        boolean emit = !stableVerdict.equals(lastEmittedVerdict) && stableNow;
        if (emit) {
            lastEmittedVerdict = stableVerdict;
        }

        return new Result(stableVerdict, helmets, heads, bestConfidence, stableNow, emit);
    }

    public static final class Result {
        public final String verdict;
        public final int helmetCount;
        public final int headCount;
        public final float confidence;
        public final boolean stable;
        public final boolean eventGenerated;

        Result(String verdict, int helmetCount, int headCount, float confidence,
               boolean stable, boolean eventGenerated) {
            this.verdict = verdict;
            this.helmetCount = helmetCount;
            this.headCount = headCount;
            this.confidence = confidence;
            this.stable = stable;
            this.eventGenerated = eventGenerated;
        }
    }
}
