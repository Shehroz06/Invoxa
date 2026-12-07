package docagent.event;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable payload referencing a document file path on disk.
 *
 * @param file       path to the document file; not null
 * @param documentId optional pre-assigned document identifier; blank values are rejected
 */
public record FilePayload(Path file, Optional<String> documentId) implements EventPayload {

    public FilePayload {
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(documentId, "documentId");
        documentId.ifPresent(id -> {
            if (id.isBlank()) {
                throw new IllegalArgumentException("documentId must not be blank");
            }
        });
    }

    /**
     * Creates a {@link FilePayload} with an explicit document identifier.
     */
    public FilePayload(Path file, String documentId) {
        this(file, Optional.of(documentId));
    }

    @Override
    public String summary() {
        return "file=" + file.getFileName() + documentId.map(id -> " (docId=" + id + ")").orElse("");
    }
}
