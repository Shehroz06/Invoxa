package docagent.event;

import docagent.TestDocs;
import docagent.model.DocumentRecord;
import org.junit.Test;

import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Tests for {@link PlatformEvent} and {@link EventPayload} creation, validation, and immutability.
 */
public class PlatformEventTest {

    @Test
    public void createsDocumentEventWithDefaultsAndDocumentId() {
        DocumentRecord doc = TestDocs.sample("invoice_acme_1001.txt");
        PlatformEvent event = PlatformEvent.create(EventType.DOCUMENT_LOADED, "test-source", new DocumentPayload(doc));

        assertFalse(event.eventId().isBlank());
        assertEquals(EventType.DOCUMENT_LOADED, event.type());
        assertEquals("test-source", event.source());
        assertEquals(doc.id(), event.effectiveIdempotencyKey().orElseThrow());
        assertTrue(event.correlationId().isEmpty());
    }

    @Test
    public void attributesPayloadDefensivelyCopiesInputMap() {
        Map<String, String> sourceMap = new HashMap<>();
        sourceMap.put("k", "v");
        AttributesPayload payload = AttributesPayload.forDocument("doc-1", sourceMap);
        sourceMap.put("k", "mutated");

        assertEquals("v", payload.attributes().get("k"));
        assertEquals("doc-1", payload.documentId().orElseThrow());
    }

    @Test(expected = UnsupportedOperationException.class)
    public void attributesPayloadReturnedMapIsUnmodifiable() {
        AttributesPayload payload = AttributesPayload.of(Map.of("a", "b"));
        payload.attributes().put("c", "d");
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsBlankEventId() {
        PlatformEvent.builder(EventType.SYSTEM, "test", AttributesPayload.of(Map.of()))
                .eventId("   ")
                .build();
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsBlankSource() {
        PlatformEvent.builder(EventType.SYSTEM, " ", AttributesPayload.of(Map.of())).build();
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsBlankCorrelationId() {
        PlatformEvent.builder(EventType.SYSTEM, "test", AttributesPayload.of(Map.of()))
                .correlationId("  ")
                .build();
    }

    @Test
    public void supportsExplicitCorrelationAndIdempotencyKeys() {
        FilePayload payload = new FilePayload(Path.of("sample.pdf"), "doc-99");
        Instant ts = Instant.parse("2026-12-17T00:00:00Z");
        PlatformEvent event = PlatformEvent.builder(EventType.DOCUMENT_DISCOVERED, "watcher", payload)
                .eventId("evt-123")
                .timestamp(ts)
                .correlationId("corr-456")
                .idempotencyKey("custom-key")
                .build();

        assertEquals("evt-123", event.eventId());
        assertEquals(ts, event.timestamp());
        assertEquals("corr-456", event.correlationId().orElseThrow());
        assertEquals("custom-key", event.effectiveIdempotencyKey().orElseThrow());
    }
}
