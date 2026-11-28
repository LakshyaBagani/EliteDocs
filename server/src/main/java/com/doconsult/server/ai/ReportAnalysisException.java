package com.doconsult.server.ai;

/** The model's output could not be turned into a valid ReportAnalysis. */
public class ReportAnalysisException extends RuntimeException {
    public ReportAnalysisException(String message) {
        super(message);
    }

    public ReportAnalysisException(String message, Throwable cause) {
        super(message, cause);
    }
}
