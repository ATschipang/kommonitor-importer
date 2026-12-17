package org.n52.kommonitor.importer.analysis;

/** Request-local analysis restrictions. Existing imports never enter this context. */
public final class AnalysisBudget implements AutoCloseable {

    private static final ThreadLocal<AnalysisBudget> CURRENT = new ThreadLocal<>();
    private final long deadline;
    private final long maxSourceBytes;

    public AnalysisBudget(long millis) {
        this(millis, Long.MAX_VALUE);
    }

    public AnalysisBudget(long millis, long maxSourceBytes) {
        this.deadline = System.nanoTime() + millis * 1_000_000L;
        this.maxSourceBytes = maxSourceBytes;
        CURRENT.set(this);
    }

    public static long maxSourceBytes() {
        AnalysisBudget current = CURRENT.get();
        return current == null ? Long.MAX_VALUE : current.maxSourceBytes;
    }

    public static boolean active() {
        return CURRENT.get() != null;
    }

    public static boolean hasTimeRemaining(long millis) {
        AnalysisBudget current = CURRENT.get();
        return current == null
                || (!Thread.currentThread().isInterrupted()
                        && current.deadline - System.nanoTime() > millis * 1_000_000L);
    }

    public static void check() {
        AnalysisBudget current = CURRENT.get();
        if (current != null && (Thread.currentThread().isInterrupted() || System.nanoTime() > current.deadline)) {
            throw timeout();
        }
    }

    public static AnalysisRejectedException timeout() {
        return new AnalysisRejectedException(
                422,
                "ANALYSIS_TIMEOUT",
                "Analysis exceeded its time limit. Import without analysis instead.");
    }

    @Override
    public void close() {
        CURRENT.remove();
    }
}
