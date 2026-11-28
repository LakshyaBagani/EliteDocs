package com.doconsult.server.ai;

import java.util.List;

/**
 * Validated AI summary of a medical report. Stored as JSON on the document and returned to clients.
 */
public record ReportAnalysis(
        boolean isMedicalReport,
        String reportType,
        String summary,
        List<String> keyFindings,
        List<AbnormalValue> abnormalValues,
        List<String> followUpSuggestions,
        String confidence,
        String confidenceReason,
        String disclaimer) {

    /** A result outside its reference range, copied as printed on the report. */
    public record AbnormalValue(
            String test,
            String value,
            String unit,
            String referenceRange,
            String flag,
            String note) {
    }
}
