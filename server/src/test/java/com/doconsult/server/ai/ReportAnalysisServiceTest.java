package com.doconsult.server.ai;

import com.doconsult.server.model.AnalysisStatus;
import com.doconsult.server.model.MedicalDocument;
import com.doconsult.server.repository.MedicalDocumentRepository;
import com.doconsult.server.service.FileStorageService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class ReportAnalysisServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private MedicalDocumentRepository repo;
    private FileStorageService storage;
    private OpenAiClient openAi;
    private ReportAnalysisService service;
    private MedicalDocument doc;
    private final UUID id = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        repo = mock(MedicalDocumentRepository.class);
        storage = mock(FileStorageService.class);
        openAi = mock(OpenAiClient.class);
        service = new ReportAnalysisService(repo, storage, openAi, new ReportAnalysisParser(mapper), mapper, null,
                "gpt-6-luna", 4000);
        doc = MedicalDocument.builder().id(id).fileName("blood.pdf").fileUrl("medical-documents/p/x.pdf")
                .contentType("application/pdf").analysisStatus(AnalysisStatus.PENDING).build();
        when(repo.findById(id)).thenReturn(Optional.of(doc));
        when(openAi.isConfigured()).thenReturn(true);
        when(storage.loadFile(anyString())).thenReturn("%PDF-1.4".getBytes());
    }

    private MedicalDocument saved() {
        ArgumentCaptor<MedicalDocument> captor = ArgumentCaptor.forClass(MedicalDocument.class);
        verify(repo).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void successStoresValidatedResultAndUsage() throws Exception {
        String body = mapper.createObjectNode()
                .put("status", "completed").put("model", "gpt-6-luna")
                .<com.fasterxml.jackson.databind.node.ObjectNode>set("output", mapper.readTree(
                        "[{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":" +
                                mapper.writeValueAsString(ReportAnalysisParserTest.VALID_OUTPUT) + "}]}]"))
                .<com.fasterxml.jackson.databind.node.ObjectNode>set("usage", mapper.readTree("{\"input_tokens\":2400,\"output_tokens\":650}"))
                .toString();
        when(openAi.createResponse(anyString())).thenReturn(body);

        service.analyze(id);

        MedicalDocument d = saved();
        assertThat(d.getAnalysisStatus()).isEqualTo(AnalysisStatus.DONE);
        assertThat(d.getAnalysisError()).isNull();
        assertThat(d.getAnalysisInputTokens()).isEqualTo(2400);
        assertThat(d.getAnalysisOutputTokens()).isEqualTo(650);
        ReportAnalysis stored = mapper.readValue(d.getAnalysisResult(), ReportAnalysis.class);
        assertThat(stored.abnormalValues()).hasSize(2);
        assertThat(d.getAnalyzedAt()).isNotNull();
    }

    @Test
    void openAiFailureMarksOnlyThisDocumentFailed() {
        when(openAi.createResponse(anyString())).thenThrow(new OpenAiException("OpenAI API error 400: could not parse PDF", 400));

        service.analyze(id);

        MedicalDocument d = saved();
        assertThat(d.getAnalysisStatus()).isEqualTo(AnalysisStatus.FAILED);
        assertThat(d.getAnalysisError()).contains("could not parse PDF");
        assertThat(d.getAnalysisResult()).isNull();
    }

    @Test
    void invalidModelOutputMarksFailed() {
        when(openAi.createResponse(anyString())).thenReturn("{\"status\":\"completed\",\"output\":[]}");
        service.analyze(id);
        assertThat(saved().getAnalysisStatus()).isEqualTo(AnalysisStatus.FAILED);
    }

    @Test
    void missingFileMarksFailedWithoutCallingOpenAi() {
        when(storage.loadFile(anyString())).thenThrow(new RuntimeException("Could not read file"));
        service.analyze(id);
        MedicalDocument d = saved();
        assertThat(d.getAnalysisStatus()).isEqualTo(AnalysisStatus.FAILED);
        assertThat(d.getAnalysisError()).doesNotContain("medical-documents"); // no internal paths leak
        verify(openAi, never()).createResponse(anyString());
    }

    @Test
    void notConfiguredMarksFailed() {
        when(openAi.isConfigured()).thenReturn(false);
        service.analyze(id);
        assertThat(saved().getAnalysisError()).contains("not configured");
    }

    @Test
    void deletedDocumentIsIgnored() {
        when(repo.findById(id)).thenReturn(Optional.empty());
        service.analyze(id);
        verify(repo, never()).save(any());
    }
}
