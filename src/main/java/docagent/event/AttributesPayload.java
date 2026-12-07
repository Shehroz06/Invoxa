package docagent.event;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable key-value payload for generic or structured metadata events.
 * Performs defensive copying on construction; returned attribute maps are unmodifiable.
 */
public record AttributesPayload(Optional<String> documentId, Map<String, String> attributes) implements EventPayload {

    public AttributesPayload {
        Objects.requireNonNull(documentId, "documentId");
        Objects.requireNonNull(attributes, "attributes");
        documentId.ifPresent(id -> {
            if (id.isBlank()) {
                throw new IllegalArgumentException("documentId must not be blank");
            }
        });
        Map<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : attributes.entrySet()) {
            String key = Objects.requireNonNull(e.getKey(), "attribute key");
            String val = Objects.requireNonNull(e.getValue(), "attribute value for " + key);
            if (key.isBlank()) {
                throw new IllegalArgumentException("attribute key must not be blank");
            }
            copy.put(key, val);
        }
        attributes = Collections.unmodifiableMap(copy);
    }

    /**
     * Creates an {@link AttributesPayload} without a document id.
     */
    public static AttributesPayload of(Map<String, String> attributes) {
        return new AttributesPayload(Optional.empty(), attributes);
    }

    /**
     * Creates an {@link AttributesPayload} bound to a document id.
     */
    public static AttributesPayload forDocument(String documentId, Map<String, String> attributes) {
        return new AttributesPayload(Optional.of(documentId), attributes);
    }

    @Override
    public String summary() {
        return documentId.map(id -> "docId=" + id + ", ").orElse("") + "attributes=" + attributes.size();
    }
}
