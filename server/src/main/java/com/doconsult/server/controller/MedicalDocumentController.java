package com.doconsult.server.controller;

import com.doconsult.server.ai.ReportAnalysisService;
import com.doconsult.server.dto.response.ApiResponse;
import com.doconsult.server.dto.response.MedicalDocumentResponse;
import com.doconsult.server.model.AnalysisStatus;
import com.doconsult.server.service.AuthService;
import com.doconsult.server.service.MedicalDocumentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/documents")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Medical Documents", description = "Patient medical reports with AI summaries")
public class MedicalDocumentController {

    private final MedicalDocumentService documentService;
    private final ReportAnalysisService analysisService;
    private final AuthService authService;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasRole('PATIENT')")
    @Operation(summary = "Upload a medical report (PDF or image); AI analysis runs in the background")
    public ResponseEntity<ApiResponse<MedicalDocumentResponse>> upload(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "documentType", required = false) String documentType,
            @RequestParam(value = "description", required = false) String description) {
        MedicalDocumentResponse doc = documentService.upload(authService.getCurrentUser(), file, documentType, description);
        queueAnalysis(doc); // after the upload transaction has committed
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success("Document uploaded", doc));
    }

    @GetMapping("/me")
    @PreAuthorize("hasRole('PATIENT')")
    @Operation(summary = "List my documents")
    public ResponseEntity<ApiResponse<List<MedicalDocumentResponse>>> listMine() {
        return ResponseEntity.ok(ApiResponse.success(documentService.listMine(authService.getCurrentUser())));
    }

    @GetMapping("/appointment/{appointmentId}")
    @Operation(summary = "List the documents of an appointment's patient (doctor or patient of that appointment)")
    public ResponseEntity<ApiResponse<List<MedicalDocumentResponse>>> listForAppointment(@PathVariable UUID appointmentId) {
        return ResponseEntity.ok(ApiResponse.success(
                documentService.listForAppointment(appointmentId, authService.getCurrentUser())));
    }

    @GetMapping("/patient/{patientId}")
    @PreAuthorize("hasRole('DOCTOR')")
    @Operation(summary = "List a patient's documents (doctors with an appointment with that patient)")
    public ResponseEntity<ApiResponse<List<MedicalDocumentResponse>>> listForPatient(@PathVariable UUID patientId) {
        return ResponseEntity.ok(ApiResponse.success(
                documentService.listForPatient(patientId, authService.getCurrentUser())));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get a document with its AI analysis")
    public ResponseEntity<ApiResponse<MedicalDocumentResponse>> get(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.success(documentService.get(id, authService.getCurrentUser())));
    }

    @GetMapping("/{id}/file")
    @Operation(summary = "Download the original file")
    public ResponseEntity<byte[]> file(@PathVariable UUID id) {
        MedicalDocumentService.StoredFile file = documentService.loadFile(id, authService.getCurrentUser());
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline()
                        .filename(file.fileName(), StandardCharsets.UTF_8).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header("X-Content-Type-Options", "nosniff")
                .body(file.content());
    }

    @PostMapping("/{id}/analyze")
    @Operation(summary = "Run the AI analysis again (patient or treating doctor)")
    public ResponseEntity<ApiResponse<MedicalDocumentResponse>> analyze(@PathVariable UUID id) {
        MedicalDocumentResponse doc = documentService.markForAnalysis(id, authService.getCurrentUser());
        queueAnalysis(doc);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.success("Analysis started", doc));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('PATIENT')")
    @Operation(summary = "Delete my document")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable UUID id) {
        documentService.delete(id, authService.getCurrentUser());
        return ResponseEntity.ok(ApiResponse.success("Document deleted", null));
    }

    private void queueAnalysis(MedicalDocumentResponse doc) {
        if (doc.getAnalysis() == null || doc.getAnalysis().getStatus() != AnalysisStatus.PENDING) {
            return;
        }
        try {
            analysisService.analyzeAsync(doc.getId());
        } catch (TaskRejectedException e) {
            log.warn("Analysis queue full, document {} not queued", doc.getId());
            documentService.markFailed(doc.getId(), "The analysis queue is busy. Please retry in a minute.");
            doc.getAnalysis().setStatus(AnalysisStatus.FAILED);
            doc.getAnalysis().setError("The analysis queue is busy. Please retry in a minute.");
        }
    }
}
