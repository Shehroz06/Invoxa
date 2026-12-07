package docagent.event;

import docagent.model.DocumentRecord;

import java.util.Objects;
import java.util.Optional;

/**
 * Immutable payload carrying an already-loaded {@link DocumentRecord}.
 *
 * @param document the immutable document record; not null
 */
public record DocumentPayload(DocumentRecord document) implements EventPayload {

    public DocumentPayload {
        Objects.requireNonNull(document, "document");
    }

    @Override
    public Optional<String> documentId() {
        return Optional.of(document.id());
    }

    @Override
    public String summary() {
        return "document=" + document.id() + " (" + document.pageCount() + " page(s))";
    }
}
