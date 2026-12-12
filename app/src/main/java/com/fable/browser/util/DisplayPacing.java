package com.fable.browser.util;

/** Window preferences only. The system and renderer control actual frame production. */
public final class DisplayPacing {
    private DisplayPacing() {}

    public static int requestedHz(boolean high, boolean saver, boolean ecoCpu, int cap,
            boolean thermalGuard, boolean adaptive, int thermalStatus) {
        if (!high || saver || ecoCpu) return 60;
        int requested = Math.max(60, Math.min(cap, 120));
        if (thermalGuard && thermalStatus >= 3) return 60;
        if (thermalGuard && adaptive && thermalStatus == 2) return Math.min(90, requested);
        return requested;
    }

    /** Zero releases our vote. Choose only modes at the existing physical resolution. */
    public static float consider(float best, int width, int height, float limit,
            int candidateWidth, int candidateHeight, float hz) {
        if (width <= 0 || height <= 0 || width != candidateWidth || height != candidateHeight ||
                !Float.isFinite(limit) || !Float.isFinite(hz) || hz < 30f || hz > limit + 0.5f) return best;
        return Math.max(hz, best);
    }

    public static long lateFrameNs(float activeHz) {
        float hz = Float.isFinite(activeHz) && activeHz >= 30 && activeHz <= 240 ? activeHz : 60f;
        return Math.round(1_050_000_000.0 / hz);
    }
}
