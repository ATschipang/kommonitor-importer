package org.n52.kommonitor.importer.analysis;

/** Public, deliberately source-free explanation. Underlying parser/transport messages stay private. */
public class AnalysisRejectedException extends IllegalArgumentException {

    private final int status;
    private final String code;

    public AnalysisRejectedException(String message) {
        this(400, message);
    }

    public AnalysisRejectedException(int status, String message) {
        this(status, "ANALYSIS_REJECTED", message);
    }

    public AnalysisRejectedException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }
}
