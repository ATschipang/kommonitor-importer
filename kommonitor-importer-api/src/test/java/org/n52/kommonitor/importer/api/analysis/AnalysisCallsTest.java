package org.n52.kommonitor.importer.api.analysis;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.n52.kommonitor.importer.analysis.AnalysisBudget;
import org.n52.kommonitor.importer.analysis.AnalysisRejectedException;
import org.n52.kommonitor.importer.exceptions.ConverterException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

public class AnalysisCallsTest {

    @Test
    @DisplayName("Test wrapped converter timeout still uses explicit timeout code")
    void testWrappedConverterTimeoutStillUsesExplicitTimeoutCode() {
        AnalysisRejectedException failure = Assertions.assertThrows(
                AnalysisRejectedException.class, () -> new AnalysisCalls().run(1000, 1024, () -> {
                    throw new ConverterException(
                            "wrapped", AnalysisBudget.timeout());
                }));
        Assertions.assertEquals("ANALYSIS_TIMEOUT", failure.getCode());
        Assertions.assertEquals(422, failure.getStatus());
    }

    @Test
    @DisplayName("Test hard timeout returns 422 while uninterruptible parser cannot admit more work")
    void testHardTimeoutReturns422WhileUninterruptibleParserCannotAdmitMoreWork() throws Exception {
        AnalysisCalls calls = new AnalysisCalls();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        long start = System.nanoTime();
        try {
            AnalysisRejectedException failure = Assertions.assertThrows(
                    AnalysisRejectedException.class,
                    () -> calls.run(100, 1024, () -> {
                        started.countDown();
                        while (release.getCount() > 0) {
                            try {
                                release.await();
                            } catch (InterruptedException ignored) {
                            }
                        }
                        AnalysisBudget.check();
                        return "too late";
                    }));
            Assertions.assertEquals(0, started.getCount());
            Assertions.assertEquals(422, failure.getStatus());
            Assertions.assertEquals("ANALYSIS_TIMEOUT", failure.getCode());
            Assertions.assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 5000);
            Assertions.assertEquals(
                    429,
                    Assertions.assertThrows(AnalysisRejectedException.class, () -> calls.run(100, 1024, () -> "second"))
                            .getStatus());
        } finally {
            release.countDown();
        }
    }

    @Test
    @DisplayName("Test worker retains user and request context but does not leak analysis restrictions")
    void testWorkerRetainsUserAndRequestContextButDoesNotLeakAnalysisRestrictions() throws Exception {
        ServletRequestAttributes attributes = new ServletRequestAttributes(new MockHttpServletRequest());
        RequestContextHolder.setRequestAttributes(attributes);
        TestingAuthenticationToken auth = new TestingAuthenticationToken("user", "test-token");
        SecurityContextHolder.getContext().setAuthentication(auth);
        try {
            AnalysisCalls calls = new AnalysisCalls();
            Assertions.assertTrue(calls.run(
                    1000,
                    1024,
                    () -> AnalysisBudget.active()
                            && RequestContextHolder.getRequestAttributes() == attributes
                            && SecurityContextHolder.getContext().getAuthentication() == auth));
            Assertions.assertFalse(AnalysisBudget.active());
        } finally {
            RequestContextHolder.resetRequestAttributes();
            SecurityContextHolder.clearContext();
        }
    }
}
