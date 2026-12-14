package com.fable.browser.engine;

import java.util.Arrays;

/** Single in-flight sample. Writers never wait for sorting, UI posting or heap inspection. */
public final class FrameWindow {
    private static final int SIZE = 120;
    private final long[] ring = new long[SIZE];
    private int cursor, count;
    private long total, late, severe, lastPublish, generation;
    private boolean busy;
    private final Sample sample = new Sample();

    /** Returns a borrowed sample at most twice a second. Caller releases it in finally. */
    public synchronized Sample record(long ns, long threshold, int hint, long nowMs) {
        if (ns < 1_000_000L || ns > 500_000_000L) return null;
        ring[cursor] = ns;
        cursor = (cursor + 1) % SIZE;
        if (count < SIZE) count++;
        total++;
        if (ns > threshold) late++;
        if (ns > 33_400_000L) severe++;
        if (busy || (total > 1 && nowMs - lastPublish < 500L)) return null;
        busy = true;
        lastPublish = nowMs;
        sample.generation = generation;
        sample.count = count;
        sample.total = total;
        sample.late = late;
        sample.severe = severe;
        sample.fps = hint;
        System.arraycopy(ring, 0, sample.values, 0, count);
        return sample;
    }

    public synchronized boolean current(Sample s) {
        return busy && s == sample && s.generation == generation;
    }
    public synchronized void release(Sample s) {
        if (s != sample || !busy) throw new IllegalStateException("Unexpected frame sample");
        busy = false;
    }
    public synchronized void reset() {
        generation++;
        cursor = count = 0;
        total = late = severe = lastPublish = 0L;
        // Never recycle a worker's scratch buffer until that worker releases it.
    }

    public static final class Sample {
        private Sample() {}
        private final long[] values = new long[SIZE];
        private int count;
        private long generation;
        public long total, late, severe;
        public int fps;
        public float p50, p95, p99;

        public void compute() {
            Arrays.sort(values, 0, count);
            p50 = values[count * 50 / 100] / 1_000_000f;
            p95 = values[count * 95 / 100] / 1_000_000f;
            p99 = values[count * 99 / 100] / 1_000_000f;
            if (fps < 1) {
                long sum = 0;
                for (int i = 0; i < count; ++i) sum += values[i];
                fps = (int)(1_000_000_000L / (sum / count));
            }
            fps = Math.max(1, Math.min(240, fps));
        }
    }
}
