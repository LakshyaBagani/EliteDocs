package com.doconsult.server.service;

import com.doconsult.server.ai.ReportAnalysis;
import com.doconsult.server.ai.ReportAnalysisParser;
import com.doconsult.server.ai.ReportAnalysisService;
import com.doconsult.server.dto.response.MedicalDocumentResponse;
import com.doconsult.server.exception.BadRequestException;
import com.doconsult.server.exception.ResourceNotFoundException;
import com.doconsult.server.model.*;
import com.doconsult.server.repository.AppointmentRepository;
import com.doconsult.server.repository.MedicalDocumentRepository;
import com.doconsult.server.repository.PatientRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Patients' uploaded medical documents. Readable only by the patient and doctors who have
 * (non-cancelled) appointments with them.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MedicalDocumentService {

    public static final Set<String> DOCUMENT_TYPES =
            Set.of("LAB_REPORT", "IMAGING", "PRESCRIPTION", "DISCHARGE_SUMMARY", "OTHER");

    private final MedicalDocumentRepository documentRepository;
    private final PatientRepository patientRepository;
    private final AppointmentRepository appointmentRepository;
    private final FileStorageService fileStorageService;
    private final ReportAnalysisService analysisService;
    private final ObjectMapper mapper;

    @Transactional
    public MedicalDocumentResponse upload(User user, MultipartFile file, String documentType, String description) {
        Patient patient = patientRepository.findByUserId(user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Patient", "userId", user.getId()));
        if (file == null || file.isEmpty()) {
            throw new BadRequestException("Please choose a file to upload");
        }
        String type = documentType == null || documentType.isBlank() ? "LAB_REPORT" : documentType.trim().toUpperCase();
        if (!DOCUMENT_TYPES.contains(type)) {
            throw new BadRequestException("Unknown document type");
        }
        // Trust the file's bytes, not the client's Content-Type header
        String contentType = sniffContentType(file);
        if (contentType == null) {
            throw new BadRequestException("Only PDF, PNG, JPEG or WebP files are accepted");
        }

        String path = fileStorageService.storeFile(file, "medical-documents/" + patient.getId());
        boolean aiEnabled = analysisService.isEnabled();
        MedicalDocument doc = MedicalDocument.builder()
                .patient(patient)
                .documentType(type)
                .fileName(sanitizeFileName(file.getOriginalFilename()))
                .fileUrl(path)
                .fileSize(file.getSize())
                .contentType(contentType)
                .description(description == null ? null : ReportAnalysisParser.truncate(description.trim(), 500))
                .analysisStatus(aiEnabled ? AnalysisStatus.PENDING : AnalysisStatus.FAILED)
                .analysisError(aiEnabled ? null : "AI analysis is not configured on this server")
                .build();
        return toResponse(documentRepository.save(doc));
    }

    @Transactional(readOnly = true)
    public List<MedicalDocumentResponse> listMine(User user) {
        Patient patient = patientRepository.findByUserId(user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Patient", "userId", user.getId()));
        return list(patient.getId());
    }

    /** Documents of an appointment's patient, for that appointment's doctor or patient. */
    @Transactional(readOnly = true)
    public List<MedicalDocumentResponse> listForAppointment(UUID appointmentId, User user) {
        Appointment appointment = appointmentRepository.findById(appointmentId)
                .orElseThrow(() -> new ResourceNotFoundException("Appointment", "id", appointmentId));
        boolean participant = appointment.getDoctor().getUser().getId().equals(user.getId())
                || appointment.getPatient().getUser().getId().equals(user.getId());
        if (!participant) {
            throw new AccessDeniedException("You do not have access to this appointment");
        }
        return list(appointment.getPatient().getId());
    }

    @Transactional(readOnly = true)
    public List<MedicalDocumentResponse> listForPatient(UUID patientId, User user) {
        if (user.getRole() != Role.DOCTOR
                || !appointmentRepository.doctorHasPatient(user.getId(), patientId, AppointmentStatus.CANCELLED)) {
            throw new AccessDeniedException("You do not have access to this patient's documents");
        }
        return list(patientId);
    }

    @Transactional(readOnly = true)
    public MedicalDocumentResponse get(UUID documentId, User user) {
        return toResponse(findAccessible(documentId, user));
    }

    @Transactional(readOnly = true)
    public StoredFile loadFile(UUID documentId, User user) {
        MedicalDocument doc = findAccessible(documentId, user);
        return new StoredFile(doc.getFileName(), doc.getContentType(), fileStorageService.loadFile(doc.getFileUrl()));
    }

    /** Marks the document for (re)analysis; the caller queues the async job after commit. */
    @Transactional
    public MedicalDocumentResponse markForAnalysis(UUID documentId, User user) {
        MedicalDocument doc = findAccessible(documentId, user);
        if (!analysisService.isEnabled()) {
            throw new BadRequestException("AI analysis is not configured on this server");
        }
        if (doc.getAnalysisStatus() == AnalysisStatus.PENDING) {
            throw new BadRequestException("Analysis is already in progress");
        }
        doc.setAnalysisStatus(AnalysisStatus.PENDING);
        doc.setAnalysisError(null);
        return toResponse(documentRepository.save(doc));
    }

    @Transactional
    public void markFailed(UUID documentId, String error) {
        documentRepository.findById(documentId).ifPresent(doc -> {
            doc.setAnalysisStatus(AnalysisStatus.FAILED);
            doc.setAnalysisError(error);
            documentRepository.save(doc);
        });
    }

    @Transactional
    public void delete(UUID documentId, User user) {
        MedicalDocument doc = documentRepository.findWithPatientById(documentId)
                .orElseThrow(() -> new ResourceNotFoundException("Document", "id", documentId));
        if (!doc.getPatient().getUser().getId().equals(user.getId())) {
            throw new AccessDeniedException("Only the patient can delete this document");
        }
        documentRepository.delete(doc);
        try {
            fileStorageService.deleteFile(doc.getFileUrl());
        } catch (RuntimeException e) {
            log.warn("Could not delete stored file for document {}", documentId);
        }
    }

    private List<MedicalDocumentResponse> list(UUID patientId) {
        return documentRepository.findByPatientIdOrderByUploadedAtDesc(patientId).stream()
                .map(this::toResponse)
                .toList();
    }

    private MedicalDocument findAccessible(UUID documentId, User user) {
        MedicalDocument doc = documentRepository.findWithPatientById(documentId)
                .orElseThrow(() -> new ResourceNotFoundException("Document", "id", documentId));
        boolean owner = doc.getPatient().getUser().getId().equals(user.getId());
        boolean treatingDoctor = user.getRole() == Role.DOCTOR && appointmentRepository.doctorHasPatient(
                user.getId(), doc.getPatient().getId(), AppointmentStatus.CANCELLED);
        if (!owner && !treatingDoctor) {
            throw new AccessDeniedException("You do not have access to this document");
        }
        return doc;
    }

    private MedicalDocumentResponse toResponse(MedicalDocument doc) {
        ReportAnalysis result = null;
        if (doc.getAnalysisResult() != null) {
            try {
                result = mapper.readValue(doc.getAnalysisResult(), ReportAnalysis.class);
            } catch (IOException e) {
                log.warn("Stored analysis for document {} is unreadable", doc.getId());
            }
        }
        return MedicalDocumentResponse.builder()
                .id(doc.getId())
                .patientId(doc.getPatient().getId())
                .documentType(doc.getDocumentType())
                .fileName(doc.getFileName())
                .contentType(doc.getContentType())
                .fileSize(doc.getFileSize())
                .description(doc.getDescription())
                .uploadedAt(doc.getUploadedAt())
                .analysis(doc.getAnalysisStatus() == null ? null : MedicalDocumentResponse.Analysis.builder()
                        .status(doc.getAnalysisStatus())
                        .result(result)
                        .error(doc.getAnalysisError())
                        .model(doc.getAnalysisModel())
                        .analyzedAt(doc.getAnalyzedAt())
                        .build())
                .build();
    }

    static String sniffContentType(MultipartFile file) {
        byte[] head = new byte[12];
        int n;
        try (InputStream in = file.getInputStream()) {
            n = in.readNBytes(head, 0, head.length);
        } catch (IOException e) {
            return null;
        }
        if (n >= 4 && head[0] == '%' && head[1] == 'P' && head[2] == 'D' && head[3] == 'F') return "application/pdf";
        if (n >= 8 && (head[0] & 0xFF) == 0x89 && head[1] == 'P' && head[2] == 'N' && head[3] == 'G') return "image/png";
        if (n >= 3 && (head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8 && (head[2] & 0xFF) == 0xFF) return "image/jpeg";
        if (n >= 12 && head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F'
                && head[8] == 'W' && head[9] == 'E' && head[10] == 'B' && head[11] == 'P') return "image/webp";
        return null;
    }

    private static String sanitizeFileName(String name) {
        if (name == null || name.isBlank()) return "document";
        String base = name.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1);
        return ReportAnalysisParser.truncate(base.replaceAll("[\\r\\n\"]", "_"), 200);
    }

    public record StoredFile(String fileName, String contentType, byte[] content) {
    }
}
