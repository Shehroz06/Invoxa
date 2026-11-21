package docagent.extract;

import docagent.model.DocumentRecord;
import docagent.model.Evidence;
import docagent.model.FieldValue;
import docagent.model.Value;

import java.util.Optional;

/**
 * Checks that an extracted value is really supported by the source document before the agent
 * trusts it. This is the guard against a tool (or, later, a language model) "hallucinating"
 * a value: the cited line must exist, must read exactly as quoted, must contain the raw text,
 * and the raw text must parse to the claimed value.
 *
 * <p>Thread safety: stateless.
 */
public final class EvidenceVerifier {

    /**
     * @param doc   the source document; not null
     * @param value a candidate value; not null
     * @return empty if the value is supported by doc; otherwise the reason it is not
     */
    public Optional<String> check(DocumentRecord doc, FieldValue value) {
        Evidence ev = value.evidence();
        if (ev.line() > doc.lineCount()) {
            return Optional.of("evidence line " + ev.line() + " is past the end of the document");
        }
        if (doc.pageOf(ev.line()) != ev.page()) {
            return Optional.of("line " + ev.line() + " is on page " + doc.pageOf(ev.line()) + ", not page " + ev.page());
        }
        String actual = doc.line(ev.line());
        if (!actual.equals(ev.snippet())) {
            return Optional.of("quoted text does not match line " + ev.line());
        }
        if (!actual.contains(value.raw())) {
            return Optional.of("\"" + value.raw() + "\" does not appear on line " + ev.line());
        }
        Optional<Value> reparsed = ValueParser.parse(value.raw(), value.type());
        if (reparsed.isEmpty() || !reparsed.get().equals(value.value())) {
            return Optional.of("\"" + value.raw() + "\" does not read as " + value.value().render());
        }
        return Optional.empty();
    }
}
