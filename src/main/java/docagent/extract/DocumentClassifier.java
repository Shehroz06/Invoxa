package docagent.extract;

import docagent.model.DocumentRecord;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Decides what kind of document the agent is looking at (INVOICE, CONTRACT, ...) by counting
 * which type's keywords occur in the text. The chosen type selects the DSL policy to apply.
 *
 * <p>Thread safety: immutable after construction (unmodifiable map of immutable Patterns).
 */
public final class DocumentClassifier {

    /** Type returned when no type scores high enough. */
    public static final String UNKNOWN = "UNKNOWN";

    private final Map<String, List<Pattern>> keywords;
    private final int minScore;

    /**
     * @param keywords type name to its keywords (matched case-insensitively as whole phrases);
     *                 types are tried in map order, which breaks ties
     * @param minScore minimum number of distinct keywords a type needs; requires minScore >= 1
     * @throws IllegalArgumentException if minScore < 1
     */
    public DocumentClassifier(Map<String, List<String>> keywords, int minScore) {
        if (minScore < 1) {
            throw new IllegalArgumentException("minScore must be >= 1");
        }
        Map<String, List<Pattern>> map = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : keywords.entrySet()) {
            List<Pattern> ps = new ArrayList<>();
            for (String k : e.getValue()) {
                ps.add(ToolSupport.labelPattern(Objects.requireNonNull(k)));
            }
            map.put(e.getKey(), List.copyOf(ps));
        }
        this.keywords = Collections.unmodifiableMap(map);
        this.minScore = minScore;
    }

    /** @return a classifier for invoices and contracts */
    public static DocumentClassifier standard() {
        Map<String, List<String>> k = new LinkedHashMap<>();
        k.put("INVOICE", List.of("invoice", "bill to", "amount due", "subtotal", "tax", "payment due", "total due"));
        k.put("CONTRACT", List.of("agreement", "contract", "party", "parties", "governing law", "effective date",
                "termination", "hereby", "lessor", "lessee"));
        return new DocumentClassifier(k, 2);
    }

    /**
     * @param doc a document; not null
     * @return the type whose keywords occur most often (counting each keyword once), the first
     *         such type in map order on a tie, or UNKNOWN if the best score is below minScore
     */
    public String classify(DocumentRecord doc) {
        String text = doc.fullText();
        String best = UNKNOWN;
        int bestScore = minScore - 1;
        for (Map.Entry<String, List<Pattern>> e : keywords.entrySet()) {
            int score = 0;
            for (Pattern p : e.getValue()) {
                if (p.matcher(text).find()) {
                    score++;
                }
            }
            if (score > bestScore) {
                best = e.getKey();
                bestScore = score;
            }
        }
        return best;
    }
}
