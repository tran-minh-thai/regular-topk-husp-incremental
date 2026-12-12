// SPDX-License-Identifier: MIT
package experiments;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Samples the heap in use every 20 milliseconds on a daemon thread and keeps
 * the largest value since the last reset. A peak between two samples can be
 * missed; the value is a sampled peak, and is reported as such.
 */
final class HeapSampler implements AutoCloseable {

    static final long PERIOD_MILLIS = 20;

    private final MemoryMXBean memory = ManagementFactory.getMemoryMXBean();
    private final AtomicLong peak = new AtomicLong();
    private final ScheduledExecutorService executor;

    HeapSampler() {
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "heap-sampler");
            t.setDaemon(true);
            return t;
        });
        executor.scheduleAtFixedRate(this::sample, 0, PERIOD_MILLIS, TimeUnit.MILLISECONDS);
    }

    private void sample() {
        long used = memory.getHeapMemoryUsage().getUsed();
        peak.accumulateAndGet(used, Math::max);
    }

    /** Starts a new peak from the heap in use now. */
    void reset() {
        peak.set(memory.getHeapMemoryUsage().getUsed());
    }

    /** The largest heap in use sampled since the last reset, including the value now. */
    long peakBytes() {
        sample();
        return peak.get();
    }

    /**
     * The heap in use after full collections: the collector is asked twice, so that objects freed by the first
     * pass's reference processing are gone, and the smaller of the two readings is returned.
     */
    static long usedAfterFullCollection() {
        MemoryMXBean bean = ManagementFactory.getMemoryMXBean();
        long least = Long.MAX_VALUE;
        for (int i = 0; i < 2; i++) {
            System.gc();
            least = Math.min(least, bean.getHeapMemoryUsage().getUsed());
        }
        return least;
    }

    long usedBytes() {
        return memory.getHeapMemoryUsage().getUsed();
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
