package com.doconsult.server.ai;

import com.doconsult.server.model.AnalysisStatus;
import com.doconsult.server.model.MedicalDocument;
import com.doconsult.server.repository.MedicalDocumentRepository;
import com.doconsult.server.service.FileStorageService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Runs the AI analysis of an uploaded document off the request thread and stores the result
 * (or the error) on the document. A failure only ever affects that one document.
 */
@Service
@Slf4j
public class ReportAnalysisService {

    private final MedicalDocumentRepository documentRepository;
    private final FileStorageService fileStorageService;
    private final OpenAiClient openAiClient;
    private final ReportAnalysisParser parser;
    private final ObjectMapper mapper;
    private final ReportAnalysisService self;
    private final String model;
    private final int maxOutputTokens;

    public ReportAnalysisService(MedicalDocumentRepository documentRepository,
                                 FileStorageService fileStorageService,
                                 OpenAiClient openAiClient,
                                 ReportAnalysisParser parser,
                                 ObjectMapper mapper,
                                 @Lazy ReportAnalysisService self,
                                 @Value("${app.openai.model:gpt-6-luna}") String model,
                                 @Value("${app.openai.max-output-tokens:4000}") int maxOutputTokens) {
        this.documentRepository = documentRepository;
        this.fileStorageService = fileStorageService;
        this.openAiClient = openAiClient;
        this.parser = parser;
        this.mapper = mapper;
        this.self = self;
        this.model = model;
        this.maxOutputTokens = maxOutputTokens;
    }

    public boolean isEnabled() {
        return openAiClient.isConfigured();
    }

    @Async("reportAnalysisExecutor")
    public void analyzeAsync(UUID documentId) {
        analyze(documentId);
    }

    /** Analyze synchronously and persist the outcome. Never throws. */
    public void analyze(UUID documentId) {
        MedicalDocument doc = documentRepository.findById(documentId).orElse(null);
        if (doc == null) {
            return;
        }
        long started = System.nanoTime();
        AnalysisStatus status;
        String result = null;
        String error = null;
        String usedModel = model;
        Integer inputTokens = null;
        Integer outputTokens = null;
        try {
            if (!openAiClient.isConfigured()) {
                throw new ReportAnalysisException("AI analysis is not configured on this server");
            }
            if (!ReportAnalysisParser.isSupported(doc.getContentType())) {
                throw new ReportAnalysisException("Unsupported file type for analysis");
            }
            byte[] content = fileStorageService.loadFile(doc.getFileUrl());
            String request = parser.buildRequest(model, doc.getFileName(), doc.getContentType(), content, maxOutputTokens);
            ReportAnalysisParser.ParsedResponse parsed = parser.parseResponse(openAiClient.createResponse(request));
            result = mapper.writeValueAsString(parsed.analysis());
            usedModel = parsed.model() != null ? parsed.model() : model;
            inputTokens = parsed.inputTokens();
            outputTokens = parsed.outputTokens();
            status = AnalysisStatus.DONE;
        } catch (Exception e) {
            status = AnalysisStatus.FAILED;
            error = userFacingError(e);
            log.warn("Report analysis failed for document {}: {}", documentId, e.getMessage());
        }
        long latencyMs = (System.nanoTime() - started) / 1_000_000;
        save(documentId, status, result, error, usedModel, inputTokens, outputTokens, latencyMs);
        log.info("Report analysis for document {} finished: {} in {} ms (tokens in={}, out={})",
                documentId, status, latencyMs, inputTokens, outputTokens);
    }

    // Re-read before saving so a document deleted meanwhile isn't resurrected
    private void save(UUID documentId, AnalysisStatus status, String result, String error, String usedModel,
                      Integer inputTokens, Integer outputTokens, long latencyMs) {
        documentRepository.findById(documentId).ifPresent(doc -> {
            doc.setAnalysisStatus(status);
            doc.setAnalysisResult(result);
            doc.setAnalysisError(error);
            doc.setAnalysisModel(usedModel);
            doc.setAnalysisInputTokens(inputTokens);
            doc.setAnalysisOutputTokens(outputTokens);
            doc.setAnalysisLatencyMs(latencyMs);
            doc.setAnalyzedAt(LocalDateTime.now());
            documentRepository.save(doc);
        });
    }

    static String userFacingError(Exception e) {
        if (e instanceof ReportAnalysisException || e instanceof OpenAiException) {
            return ReportAnalysisParser.truncate(e.getMessage(), 500);
        }
        return "Analysis failed unexpectedly. Please try again.";
    }

    /** Documents left PENDING by a restart are queued again. */
    @EventListener(ApplicationReadyEvent.class)
    public void resumePending() {
        var pending = documentRepository.findByAnalysisStatus(AnalysisStatus.PENDING);
        if (!pending.isEmpty()) {
            log.info("Re-queueing {} pending report analyses", pending.size());
            pending.forEach(d -> self.analyzeAsync(d.getId()));
        }
    }
}
