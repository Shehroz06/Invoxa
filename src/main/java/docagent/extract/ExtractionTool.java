package docagent.extract;

import docagent.model.DocumentRecord;
import docagent.model.FieldSpec;
import docagent.model.FieldType;
import docagent.model.FieldValue;

import java.util.Optional;

/**
 * A strategy for finding one field's value in a document. The agent chooses among tools at
 * run time based on their cost and expected reliability (see {@link ToolPlanner}).
 *
 * <p>Implementations must be stateless or thread-safe, because one tool instance is shared by
 * every worker thread.
 */
public interface ExtractionTool {

    /** @return the tool's unique name, as used in the policy DSL (e.g. "layout") */
    String name();

    /** @return what one call costs, in thousandths of a credit; >= 0 */
    long costMillis();

    /**
     * @param type a field type
     * @return the estimated probability, in [0,1), that this tool returns the right value for a
     *         field of this type when the field is present in the document
     */
    double prior(FieldType type);

    /**
     * Looks for the field described by spec.
     *
     * @param doc  the document; not null
     * @param spec what to look for; not null
     * @return the value found, with confidence and evidence pointing at a real line of doc whose
     *         text contains the returned raw text; empty if the tool found nothing usable
     */
    Optional<FieldValue> extract(DocumentRecord doc, FieldSpec spec);
}
