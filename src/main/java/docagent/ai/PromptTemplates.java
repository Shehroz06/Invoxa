package docagent.ai;

import docagent.model.DocumentRecord;
import docagent.model.ExtractionResult;
import docagent.model.FieldSpec;
import docagent.model.FieldValue;

import java.util.Collection;
import java.util.List;

/**
 * Structured prompt templates. Every prompt asks for strict JSON, shows the document with
 * explicit page/line numbers, and requires verbatim quotes so the Java {@code EvidenceVerifier}
 * can check every claim. Prompts state that the model's output is advisory only.
 *
 * <p>Stateless.
 */
public final class PromptTemplates {

    /** Documents longer than this are truncated in prompts (keeps cost and latency bounded). */
    static final int MAX_LINES = 400;
    static final int MAX_LINE_CHARS = 300;

    static final String SYSTEM = """
            You are a careful document-analysis assistant inside an automated document pipeline.
            Your output is ADVISORY ONLY: Java code verifies every value against the source text and
            applies the business rules. You never approve payments, never make final decisions, and
            never invent values. If a value is not literally present in the document, report it as
            not found. Respond with a single JSON object and nothing else.""";

    private PromptTemplates() {
    }

    /** @return the document rendered as "[p{page} L{line}] text" rows, truncated if very long */
    static String numberedLines(DocumentRecord doc) {
        StringBuilder b = new StringBuilder();
        int n = Math.min(doc.lineCount(), MAX_LINES);
        for (int line = 1; line <= n; line++) {
            String text = doc.line(line);
            if (text.length() > MAX_LINE_CHARS) {
                text = text.substring(0, MAX_LINE_CHARS);
            }
            b.append("[p").append(doc.pageOf(line)).append(" L").append(line).append("] ").append(text).append('\n');
        }
        if (doc.lineCount() > MAX_LINES) {
            b.append("... (").append(doc.lineCount() - MAX_LINES).append(" more lines omitted)\n");
        }
        return b.toString();
    }

    /**
     * @param doc    the document
     * @param docType the document type chosen by the classifier
     * @param specs  fields still needed
     * @return the field-extraction request
     */
    public static GeminiRequest extraction(DocumentRecord doc, String docType, List<FieldSpec> specs) {
        StringBuilder fields = new StringBuilder();
        for (FieldSpec s : specs) {
            fields.append("- ").append(s.name()).append(" (type ").append(s.type().name().toLowerCase())
                    .append("; usual labels: ").append(String.join(", ", s.labels())).append(")\n");
        }
        String prompt = """
                Document type: %s
                Extract these fields:
                %s
                Rules:
                - "raw" must be copied EXACTLY (same characters) from ONE line of the document.
                - "line" and "page" must be the numbers shown in [p.. L..] for that line.
                - "quote" must be the full text of that line, copied exactly.
                - "value" is your normalised reading: dates as YYYY-MM-DD, money/number as plain digits
                  with a dot for decimals (no currency symbols or thousands separators), text as-is.
                - If a field is absent or you are unsure, set "found": false and leave other keys out.
                - "confidence" is your own estimate in [0,1].
                Answer with JSON of exactly this shape:
                {"fields":[{"name":"<field>","found":true,"raw":"...","value":"...","page":1,"line":1,"quote":"...","confidence":0.0}]}

                Document:
                %s""".formatted(docType, fields, numberedLines(doc));
        return new GeminiRequest("extract", SYSTEM, prompt, true);
    }

    /**
     * @param doc   the document
     * @param types the document types the platform has policies for
     * @return the classification request
     */
    public static GeminiRequest classification(DocumentRecord doc, Collection<String> types) {
        String prompt = """
                Classify the document into exactly one of these types: %s, or UNKNOWN if none fits.
                Answer with JSON: {"type":"<TYPE>","confidence":0.0,"reason":"<one short sentence>"}

                Document:
                %s""".formatted(String.join(", ", types), numberedLines(doc));
        return new GeminiRequest("classify", SYSTEM, prompt, true);
    }

    /**
     * @param anomaly  one-line anomaly description
     * @param evidence facts found by the deterministic rule
     * @param result   the invoice's extraction result
     * @return the anomaly-investigation request
     */
    public static GeminiRequest investigation(String anomaly, List<String> evidence, ExtractionResult result) {
        StringBuilder fields = new StringBuilder();
        for (FieldValue v : result.fields().values()) {
            fields.append("- ").append(v.name()).append(" = ").append(v.value().render())
                    .append(" (source line: \"").append(v.evidence().snippet().strip()).append("\")\n");
        }
        String prompt = """
                A deterministic rule flagged a financial anomaly on a %s document (%s).
                Anomaly: %s
                Evidence:
                %s
                Extracted fields:
                %s
                Policy escalations so far: %s
                Investigate as an analyst: explain why this may be suspicious, list plausible innocent and
                fraudulent explanations, and what a reviewer should verify before any payment. You must not
                recommend paying or approving; a human decides.
                Answer with JSON: {"summary":"<at most 3 sentences>","likelyCauses":["..."],"checks":["..."],"risk":"low|medium|high"}"""
                .formatted(result.docType(), result.source(), anomaly, "- " + String.join("\n- ", evidence),
                        fields, result.escalations());
        return new GeminiRequest("investigate", SYSTEM, prompt, true);
    }

    /**
     * @param result    the extraction result under review
     * @param lowFields description of the low-confidence fields
     * @return the discrepancy-explanation request
     */
    public static GeminiRequest explanation(ExtractionResult result, String lowFields) {
        StringBuilder fields = new StringBuilder();
        for (FieldValue v : result.fields().values()) {
            fields.append("- ").append(v.name()).append(" = ").append(v.value().render())
                    .append(" (confidence ").append(String.format(java.util.Locale.ROOT, "%.2f", v.confidence()))
                    .append(", via ").append(v.tool()).append(", source line: \"").append(v.evidence().snippet()).append("\")\n");
        }
        String prompt = """
                A %s document was extracted automatically. Some fields have low confidence: %s
                Extracted fields:
                %s
                Policy flags: %s
                Policy escalations: %s
                Explain briefly what a human reviewer should double-check and why. Do not decide the outcome.
                Answer with JSON: {"summary":"<at most 3 sentences>","checks":["<item>", "..."]}"""
                .formatted(result.docType(), lowFields, fields, result.flags(), result.escalations());
        return new GeminiRequest("explain", SYSTEM, prompt, true);
    }
}
