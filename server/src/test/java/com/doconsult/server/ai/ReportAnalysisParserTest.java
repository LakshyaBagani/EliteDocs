package com.doconsult.server.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReportAnalysisParserTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final ReportAnalysisParser parser = new ReportAnalysisParser(mapper);

    static final String VALID_OUTPUT = """
            {"is_medical_report":true,"report_type":"Blood test",
             "summary":"Your hemoglobin is low and your blood sugar and cholesterol are high.",
             "key_findings":["Low hemoglobin","High fasting glucose","High HbA1c"],
             "abnormal_values":[
               {"test":"Hemoglobin","value":"10.8","unit":"g/dL","reference_range":"13.0 - 17.0","flag":"LOW","note":"May indicate anemia"},
               {"test":"HbA1c","value":"6.9","unit":"%","reference_range":"4.0 - 5.6","flag":"high","note":"In the diabetic range"}],
             "follow_up_suggestions":["Discuss diabetes management with your doctor"],
             "confidence":"high","confidence_reason":"Clear printed report"}
            """;

    /** A Responses API body with a reasoning item, a message with the given text, and usage. */
    private String response(String status, String outputText) {
        ObjectNode root = mapper.createObjectNode();
        root.put("id", "resp_test");
        root.put("status", status);
        root.put("model", "gpt-6-luna");
        root.putNull("error");
        var output = root.putArray("output");
        output.addObject().put("type", "reasoning");
        var msg = output.addObject();
        msg.put("type", "message");
        msg.putArray("content").addObject().put("type", "output_text").put("text", outputText);
        root.putObject("usage").put("input_tokens", 2394).put("output_tokens", 700);
        return root.toString();
    }

    @Test
    void buildsPdfRequestWithInputFileAndStrictSchema() throws Exception {
        String json = parser.buildRequest("gpt-6-luna", "blood.pdf", "application/pdf",
                "%PDF-1.4 test".getBytes(StandardCharsets.UTF_8), 4000);
        JsonNode req = mapper.readTree(json);

        assertThat(req.path("model").asText()).isEqualTo("gpt-6-luna");
        assertThat(req.path("store").asBoolean(true)).isFalse();
        JsonNode file = req.path("input").get(0).path("content").get(1);
        assertThat(file.path("type").asText()).isEqualTo("input_file");
        assertThat(file.path("filename").asText()).isEqualTo("blood.pdf");
        assertThat(file.path("file_data").asText()).startsWith("data:application/pdf;base64,");

        JsonNode format = req.path("text").path("format");
        assertThat(format.path("type").asText()).isEqualTo("json_schema");
        assertThat(format.path("strict").asBoolean()).isTrue();
        JsonNode schema = format.path("schema");
        assertThat(schema.path("additionalProperties").asBoolean(true)).isFalse();
        assertThat(schema.path("required")).hasSize(schema.path("properties").size());
        JsonNode item = schema.path("properties").path("abnormal_values").path("items");
        assertThat(item.path("required")).hasSize(6);
        assertThat(item.path("properties").path("flag").path("enum").toString()).contains("HIGH", "LOW", "CRITICAL_HIGH");
    }

    @Test
    void buildsImageRequestWithInputImage() throws Exception {
        JsonNode req = mapper.readTree(parser.buildRequest("m", "lab.jpg", "image/jpeg", new byte[]{1, 2, 3}, 100));
        JsonNode image = req.path("input").get(0).path("content").get(1);
        assertThat(image.path("type").asText()).isEqualTo("input_image");
        assertThat(image.path("image_url").asText()).startsWith("data:image/jpeg;base64,");
    }

    @Test
    void rejectsUnsupportedFileType() {
        assertThatThrownBy(() -> parser.buildRequest("m", "a.txt", "text/plain", new byte[0], 100))
                .isInstanceOf(ReportAnalysisException.class);
    }

    @Test
    void parsesValidResponseAndNormalizesEnums() {
        ReportAnalysisParser.ParsedResponse parsed = parser.parseResponse(response("completed", VALID_OUTPUT));
        ReportAnalysis a = parsed.analysis();

        assertThat(a.isMedicalReport()).isTrue();
        assertThat(a.abnormalValues()).extracting(ReportAnalysis.AbnormalValue::test).containsExactly("Hemoglobin", "HbA1c");
        assertThat(a.abnormalValues()).extracting(ReportAnalysis.AbnormalValue::flag).containsExactly("LOW", "HIGH");
        assertThat(a.abnormalValues().get(0).referenceRange()).isEqualTo("13.0 - 17.0");
        assertThat(a.confidence()).isEqualTo("HIGH");
        assertThat(a.disclaimer()).isEqualTo(ReportAnalysisParser.DISCLAIMER);
        assertThat(parsed.inputTokens()).isEqualTo(2394);
        assertThat(parsed.outputTokens()).isEqualTo(700);
        assertThat(parsed.model()).isEqualTo("gpt-6-luna");
    }

    @Test
    void disclaimerAlwaysComesFromServerNotModel() {
        String withDisclaimer = VALID_OUTPUT.replace("\"confidence\":\"high\"", "\"disclaimer\":\"This is a diagnosis\",\"confidence\":\"high\"");
        ReportAnalysis a = parser.parseResponse(response("completed", withDisclaimer)).analysis();
        assertThat(a.disclaimer()).isEqualTo(ReportAnalysisParser.DISCLAIMER);
    }

    @Test
    void refusalIsAnError() {
        ObjectNode root = (ObjectNode) readTree(response("completed", "x"));
        ObjectNode content = (ObjectNode) root.path("output").get(1).path("content").get(0);
        content.removeAll();
        content.put("type", "refusal").put("refusal", "I can't help with that.");
        assertThatThrownBy(() -> parser.parseResponse(root.toString()))
                .isInstanceOf(ReportAnalysisException.class)
                .hasMessageContaining("declined");
    }

    @Test
    void incompleteResponseIsAnError() {
        ObjectNode root = (ObjectNode) readTree(response("incomplete", "{\"is_medical"));
        root.putObject("incomplete_details").put("reason", "max_output_tokens");
        assertThatThrownBy(() -> parser.parseResponse(root.toString()))
                .isInstanceOf(ReportAnalysisException.class)
                .hasMessageContaining("max_output_tokens");
    }

    @Test
    void malformedJsonIsAnError() {
        assertThatThrownBy(() -> parser.parseResponse(response("completed", "Here is the summary: {oops")))
                .isInstanceOf(ReportAnalysisException.class)
                .hasMessageContaining("not valid JSON");
        assertThatThrownBy(() -> parser.parseResponse("<html>502 Bad Gateway</html>"))
                .isInstanceOf(ReportAnalysisException.class);
    }

    @Test
    void missingFieldIsAnError() {
        String noSummary = VALID_OUTPUT.replace("\"summary\":\"Your hemoglobin is low and your blood sugar and cholesterol are high.\",", "");
        assertThatThrownBy(() -> parser.parseResponse(response("completed", noSummary)))
                .isInstanceOf(ReportAnalysisException.class)
                .hasMessageContaining("summary");
    }

    @Test
    void invalidFlagIsAnError() {
        String badFlag = VALID_OUTPUT.replace("\"flag\":\"LOW\"", "\"flag\":\"SORT_OF_LOW\"");
        assertThatThrownBy(() -> parser.parseResponse(response("completed", badFlag)))
                .isInstanceOf(ReportAnalysisException.class)
                .hasMessageContaining("Invalid flag");
    }

    @Test
    void wrongTypesAreErrors() {
        String numericValue = VALID_OUTPUT.replace("\"value\":\"10.8\"", "\"value\":10.8");
        assertThatThrownBy(() -> parser.parseResponse(response("completed", numericValue)))
                .isInstanceOf(ReportAnalysisException.class);
        String stringBool = VALID_OUTPUT.replace("\"is_medical_report\":true", "\"is_medical_report\":\"yes\"");
        assertThatThrownBy(() -> parser.parseResponse(response("completed", stringBool)))
                .isInstanceOf(ReportAnalysisException.class);
    }

    @Test
    void longListsAndTextAreCapped() {
        StringBuilder findings = new StringBuilder();
        for (int i = 0; i < 100; i++) findings.append(i == 0 ? "" : ",").append("\"finding ").append(i).append("\"");
        String big = VALID_OUTPUT.replace("[\"Low hemoglobin\",\"High fasting glucose\",\"High HbA1c\"]", "[" + findings + "]")
                .replace("Clear printed report", "x".repeat(5000));
        ReportAnalysis a = parser.parseResponse(response("completed", big)).analysis();
        assertThat(a.keyFindings()).hasSize(ReportAnalysisParser.MAX_ITEMS);
        assertThat(a.confidenceReason().length()).isLessThanOrEqualTo(ReportAnalysisParser.MAX_TEXT);
    }

    @Test
    void notAMedicalReportIsStillValid() {
        String other = """
                {"is_medical_report":false,"report_type":"Restaurant receipt","summary":"This is not a medical document.",
                 "key_findings":[],"abnormal_values":[],"follow_up_suggestions":[],"confidence":"LOW","confidence_reason":"Not medical"}
                """;
        ReportAnalysis a = parser.parseResponse(response("completed", other)).analysis();
        assertThat(a.isMedicalReport()).isFalse();
        assertThat(a.abnormalValues()).isEmpty();
    }

    private JsonNode readTree(String s) {
        try {
            return mapper.readTree(s);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
