package com.doconsult.server.dto.response;

import com.doconsult.server.ai.ReportAnalysis;
import com.doconsult.server.model.AnalysisStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MedicalDocumentResponse {
    private UUID id;
    private UUID patientId;
    private String documentType;
    private String fileName;
    private String contentType;
    private Long fileSize;
    private String description;
    private LocalDateTime uploadedAt;
    private Analysis analysis;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Analysis {
        private AnalysisStatus status;
        private ReportAnalysis result;
        private String error;
        private String model;
        private LocalDateTime analyzedAt;
    }
}
