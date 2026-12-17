package org.n52.kommonitor.importer.api.analysis;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.n52.kommonitor.importer.analysis.AnalysisBudget;
import org.n52.kommonitor.importer.analysis.AnalysisRejectedException;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/** One bounded worker. A parser ignoring interruption cannot admit more work. */
final class AnalysisCalls {

    private final AtomicBoolean active = new AtomicBoolean();
    private final ExecutorService executor =
            new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(1), task -> {
                Thread t = new Thread(task, "import-analysis");
                t.setDaemon(true);
                return t;
            });

    <T> T run(long milliseconds, long maxSourceBytes, Callable<T> task) throws Exception {
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        SecurityContext security = SecurityContextHolder.getContext();
        if (!active.compareAndSet(false, true)) {
            throw new AnalysisRejectedException(
                    429,
                    "The previous analysis is still stopping. Try again or import without analysis.");
        }
        Future<T> future;
        try {
            future = executor.submit(() -> {
                RequestContextHolder.setRequestAttributes(request);
                SecurityContextHolder.setContext(security);
                try (AnalysisBudget budget = new AnalysisBudget(milliseconds, maxSourceBytes)) {
                    return task.call();
                } finally {
                    RequestContextHolder.resetRequestAttributes();
                    SecurityContextHolder.clearContext();
                    active.set(false);
                }
            });
        } catch (RejectedExecutionException busy) {
            active.set(false);
            throw new AnalysisRejectedException(
                    429,
                    "The previous analysis is still stopping. Try again or import without analysis.");
        }
        try {
            return future.get(milliseconds, TimeUnit.MILLISECONDS);
        } catch (TimeoutException timeout) {
            future.cancel(true);
            throw AnalysisBudget.timeout();
        } catch (InterruptedException interrupted) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw AnalysisBudget.timeout();
        } catch (ExecutionException failed) {
            for (Throwable cause = failed.getCause(); cause != null; cause = cause.getCause()) {
                if (cause instanceof AnalysisRejectedException rejected
                        && "ANALYSIS_TIMEOUT".equals(rejected.getCode())) {
                    throw rejected;
                }
            }
            if (failed.getCause() instanceof Exception cause) {
                throw cause;
            }
            throw failed;
        }
    }
}
