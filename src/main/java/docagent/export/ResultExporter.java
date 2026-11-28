package docagent.export;

import docagent.agent.RunReport;
import docagent.model.AuditEvent;
import docagent.model.ExtractionResult;
import docagent.model.FieldValue;
import docagent.model.ReviewTicket;
import docagent.model.Status;
import docagent.model.Value;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Writes a run's results as JSON and CSV:
 * results.json (everything, with evidence), results.csv (one row per document, one column per
 * field), review_queue.json (documents waiting for a human) and audit_log.csv (every event).
 * No JSON library is needed; strings are escaped by hand.
 */
public final class ResultExporter {

    private ResultExporter() {
    }

    /**
     * @param report a finished run; not null
     * @param outDir output folder (created if needed); not null
     * @return the files written
     * @throws IOException if writing fails
     */
    public static List<Path> export(RunReport report, Path outDir) throws IOException {
        Files.createDirectories(outDir);
        List<Path> files = List.of(outDir.resolve("results.json"), outDir.resolve("results.csv"),
                outDir.resolve("review_queue.json"), outDir.resolve("audit_log.csv"));
        Files.writeString(files.get(0), resultsJson(report), StandardCharsets.UTF_8);
        Files.writeString(files.get(1), resultsCsv(report.results()), StandardCharsets.UTF_8);
        Files.writeString(files.get(2), reviewJson(report.reviews()), StandardCharsets.UTF_8);
        Files.writeString(files.get(3), auditCsv(report.audit()), StandardCharsets.UTF_8);
        return files;
    }

    /**
     * @param report a run
     * @return the run as a JSON document
     */
    public static String resultsJson(RunReport report) {
        StringBuilder sb = new StringBuilder("{\n  \"run\": {");
        sb.append("\"workers\": ").append(report.workers())
          .append(", \"documents\": ").append(report.results().size())
          .append(", \"approved\": ").append(report.count(Status.APPROVED))
          .append(", \"needsReview\": ").append(report.count(Status.NEEDS_REVIEW))
          .append(", \"rejected\": ").append(report.count(Status.REJECTED))
          .append(", \"creditsSpent\": ").append(credits(report.spentMillis()))
          .append(", \"creditLimit\": ").append(credits(report.limitMillis()))
          .append(", \"elapsedMs\": ").append(report.elapsedMillis()).append("},\n  \"documents\": [");
        List<ExtractionResult> results = report.results();
        for (int i = 0; i < results.size(); i++) {
            sb.append(i == 0 ? "\n" : ",\n").append(documentJson(results.get(i)));
        }
        return sb.append("\n  ]\n}\n").toString();
    }

    private static String documentJson(ExtractionResult r) {
        StringBuilder sb = new StringBuilder("    {");
        sb.append("\"id\": ").append(q(r.docId()))
          .append(", \"source\": ").append(q(r.source()))
          .append(", \"type\": ").append(q(r.docType()))
          .append(", \"policy\": ").append(q(r.policy()))
          .append(", \"status\": ").append(q(r.status().name()))
          .append(", \"cost\": ").append(credits(r.costMillis()))
          .append(", \"worker\": ").append(q(r.worker()))
          .append(", \"elapsedMs\": ").append(r.elapsedMillis())
          .append(",\n      \"fields\": {");
        int i = 0;
        for (FieldValue f : r.fields().values()) {
            sb.append(i++ == 0 ? "\n" : ",\n").append("        ").append(q(f.name())).append(": {")
              .append("\"value\": ").append(q(f.value().render()))
              .append(", \"type\": ").append(q(f.type().name()))
              .append(", \"raw\": ").append(q(f.raw()))
              .append(", \"confidence\": ").append(f.confidence())
              .append(", \"tool\": ").append(q(f.tool()))
              .append(", \"page\": ").append(f.evidence().page())
              .append(", \"line\": ").append(f.evidence().line())
              .append(", \"evidence\": ").append(q(f.evidence().snippet().strip())).append('}');
        }
        sb.append(r.fields().isEmpty() ? "}" : "\n      }");
        sb.append(",\n      \"derived\": {");
        sb.append(r.derived().entrySet().stream().map(e -> q(e.getKey()) + ": " + q(e.getValue().render()))
                .collect(Collectors.joining(", ")));
        sb.append("},\n      \"flags\": ").append(array(r.flags()))
          .append(",\n      \"escalations\": ").append(array(r.escalations()))
          .append(",\n      \"notes\": ").append(array(r.notes()))
          .append(",\n      \"rejection\": ").append(r.rejection().map(ResultExporter::q).orElse("null"))
          .append("}");
        return sb.toString();
    }

    /**
     * @param results results
     * @return CSV with fixed columns, then one column per field name seen in any result
     */
    public static String resultsCsv(List<ExtractionResult> results) {
        Set<String> fieldNames = new LinkedHashSet<>();
        for (ExtractionResult r : results) {
            fieldNames.addAll(r.fields().keySet());
            fieldNames.addAll(r.derived().keySet());
        }
        List<String> header = new ArrayList<>(List.of("id", "type", "policy", "status", "cost", "worker",
                "flags", "escalations", "rejection"));
        header.addAll(fieldNames);
        StringBuilder sb = new StringBuilder(csvRow(header));
        for (ExtractionResult r : results) {
            List<String> row = new ArrayList<>(List.of(r.docId(), r.docType(), r.policy(), r.status().name(),
                    credits(r.costMillis()), r.worker(), String.join(" | ", r.flags()),
                    String.join(" | ", r.escalations()), r.rejection().orElse("")));
            for (String name : fieldNames) {
                FieldValue f = r.fields().get(name);
                Value d = r.derived().get(name);
                row.add(f != null ? f.value().render() : d != null ? d.render() : "");
            }
            sb.append(csvRow(row));
        }
        return sb.toString();
    }

    private static String reviewJson(List<ReviewTicket> tickets) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < tickets.size(); i++) {
            ReviewTicket t = tickets.get(i);
            sb.append(i == 0 ? "\n" : ",\n").append("  {\"docId\": ").append(q(t.docId()))
              .append(", \"source\": ").append(q(t.source()))
              .append(", \"createdAt\": ").append(q(t.createdAt().toString()))
              .append(", \"reasons\": ").append(array(t.reasons())).append('}');
        }
        return sb.append(tickets.isEmpty() ? "]\n" : "\n]\n").toString();
    }

    private static String auditCsv(List<AuditEvent> events) {
        StringBuilder sb = new StringBuilder(csvRow(List.of("seq", "time", "doc", "actor", "kind", "detail")));
        for (AuditEvent e : events) {
            sb.append(csvRow(List.of(Long.toString(e.seq()), e.time().toString(), e.docId(), e.actor(), e.kind(), e.detail())));
        }
        return sb.toString();
    }

    private static String credits(long millis) {
        return BigDecimal.valueOf(millis).movePointLeft(3).stripTrailingZeros().toPlainString();
    }

    private static String array(List<String> items) {
        return items.stream().map(ResultExporter::q).collect(Collectors.joining(", ", "[", "]"));
    }

    /**
     * @param s a string
     * @return s as a JSON string literal
     */
    static String q(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    private static String csvRow(List<String> cells) {
        return cells.stream().map(ResultExporter::csvCell).collect(Collectors.joining(",")) + "\r\n";
    }

    private static String csvCell(String s) {
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }
}
