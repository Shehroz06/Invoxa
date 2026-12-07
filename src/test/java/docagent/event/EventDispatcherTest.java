package docagent.event;

import docagent.TestDocs;
import docagent.adt.AuditTrail;
import docagent.model.DocumentRecord;
import org.junit.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Tests routing, validation, idempotency, concurrency, and failure handling in {@link EventDispatcher}.
 */
public class EventDispatcherTest {

    @Test
    public void routesValidEventToMultipleHandlersInOrder() {
        AuditTrail audit = new AuditTrail();
        EventRouter router = new EventRouter();
        List<String> calls = new ArrayList<>();
        router.register(EventType.SYSTEM, e -> calls.add("h1:" + e.eventId()));
        router.register(EventType.SYSTEM, e -> calls.add("h2:" + e.eventId()));

        EventDispatcher dispatcher = new EventDispatcher(router, new IdempotencyGuard(), audit);
        PlatformEvent event = PlatformEvent.builder(EventType.SYSTEM, "test", AttributesPayload.of(Map.of("x", "1")))
                .eventId("evt-1")
                .build();

        EventProcessingRecord rec = dispatcher.dispatch(event);
        assertEquals(EventStatus.COMPLETED, rec.status());
        assertEquals(List.of("h1:evt-1", "h2:evt-1"), calls);
        assertTrue(audit.snapshot().stream().anyMatch(a -> a.kind().equals("EVENT_COMPLETED")));
    }

    @Test
    public void rejectsNullAndInvalidPayloadEvents() {
        AuditTrail audit = new AuditTrail();
        EventDispatcher dispatcher = new EventDispatcher(new EventRouter(), new IdempotencyGuard(), audit);

        EventProcessingRecord nullOutcome = dispatcher.dispatch(null);
        assertEquals(EventStatus.REJECTED, nullOutcome.status());

        // DOCUMENT_LOADED requires DocumentPayload, not AttributesPayload
        PlatformEvent bad = PlatformEvent.create(
                EventType.DOCUMENT_LOADED, "test", AttributesPayload.forDocument("doc-1", Map.of()));
        EventProcessingRecord badOutcome = dispatcher.dispatch(bad);
        assertEquals(EventStatus.REJECTED, badOutcome.status());
        assertEquals(2, audit.snapshot().stream().filter(a -> a.kind().equals("EVENT_REJECTED")).count());
    }

    @Test
    public void reportsUnroutedEventTypeWithoutCrashing() {
        AuditTrail audit = new AuditTrail();
        EventDispatcher dispatcher = new EventDispatcher(new EventRouter(), new IdempotencyGuard(), audit);
        PlatformEvent event = PlatformEvent.create(EventType.SCHEDULED_TASK, "cron", AttributesPayload.of(Map.of()));

        EventProcessingRecord rec = dispatcher.dispatch(event);
        assertEquals(EventStatus.UNROUTED, rec.status());
    }

    @Test
    public void preventsDuplicateEventIdsAndDuplicateDocumentIngestions() {
        AuditTrail audit = new AuditTrail();
        EventRouter router = new EventRouter();
        AtomicInteger handled = new AtomicInteger();
        router.register(EventType.DOCUMENT_LOADED, e -> handled.incrementAndGet());
        router.register(EventType.DOCUMENT_UPLOADED, e -> handled.incrementAndGet());
        router.register(EventType.LOW_CONFIDENCE_EXTRACTION, e -> handled.incrementAndGet());

        EventDispatcher dispatcher = new EventDispatcher(router, new IdempotencyGuard(), audit);
        DocumentRecord doc = TestDocs.sample("invoice_acme_1001.txt");

        PlatformEvent first = PlatformEvent.builder(EventType.DOCUMENT_LOADED, "stream", new DocumentPayload(doc))
                .eventId("evt-first")
                .build();
        PlatformEvent sameEventId = PlatformEvent.builder(EventType.DOCUMENT_LOADED, "stream", new DocumentPayload(doc))
                .eventId("evt-first")
                .build();
        PlatformEvent differentEventSameDoc = PlatformEvent.builder(
                        EventType.DOCUMENT_UPLOADED, "rest", new FilePayload(Path.of("invoice_acme_1001.txt"), doc.id()))
                .eventId("evt-second")
                .build();

        assertEquals(EventStatus.COMPLETED, dispatcher.dispatch(first).status());
        // Exact duplicate eventId preserves completed status and does not re-run handler
        assertEquals(EventStatus.COMPLETED, dispatcher.dispatch(sameEventId).status());
        // Different eventId for the same document ingestion is deduplicated
        assertEquals(EventStatus.DUPLICATE, dispatcher.dispatch(differentEventSameDoc).status());
        assertEquals(1, handled.get());

        // Follow-up non-ingestion event for the same document is allowed once
        PlatformEvent followUp = PlatformEvent.create(
                EventType.LOW_CONFIDENCE_EXTRACTION, "agent", AttributesPayload.forDocument(doc.id(), Map.of("field", "total")));
        assertEquals(EventStatus.COMPLETED, dispatcher.dispatch(followUp).status());
        assertEquals(2, handled.get());
    }

    @Test
    public void concurrentDuplicateSubmissionsProcessDocumentExactlyOnce() throws Exception {
        AuditTrail audit = new AuditTrail();
        EventRouter router = new EventRouter();
        AtomicInteger executions = new AtomicInteger();
        router.register(EventType.DOCUMENT_LOADED, e -> executions.incrementAndGet());

        EventDispatcher dispatcher = new EventDispatcher(router, new IdempotencyGuard(), audit);
        DocumentRecord doc = TestDocs.sample("invoice_acme_1001.txt");

        int threads = 24;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<EventProcessingRecord>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                PlatformEvent event = PlatformEvent.builder(EventType.DOCUMENT_LOADED, "concurrent-test", new DocumentPayload(doc))
                        .eventId("evt-" + idx)
                        .build();
                ready.countDown();
                start.await();
                return dispatcher.dispatch(event);
            }));
        }
        ready.await();
        start.countDown();

        List<EventStatus> statuses = Collections.synchronizedList(new ArrayList<>());
        for (Future<EventProcessingRecord> f : futures) {
            statuses.add(f.get().status());
        }
        pool.shutdownNow();

        assertEquals(1, executions.get());
        assertEquals(1, statuses.stream().filter(s -> s == EventStatus.COMPLETED).count());
        assertEquals(threads - 1, statuses.stream().filter(s -> s == EventStatus.DUPLICATE).count());
    }

    @Test
    public void handlerFailureIsRecordedAndReleasesDocumentKeyForFreshRetry() {
        AuditTrail audit = new AuditTrail();
        EventRouter router = new EventRouter();
        AtomicInteger attempts = new AtomicInteger();
        router.register(EventType.DOCUMENT_DISCOVERED, e -> {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("transient failure");
            }
        });

        EventDispatcher dispatcher = new EventDispatcher(router, new IdempotencyGuard(), audit);
        FilePayload payload = new FilePayload(Path.of("invoice_acme_1001.txt"), "doc-retry");

        PlatformEvent first = PlatformEvent.builder(EventType.DOCUMENT_DISCOVERED, "watcher", payload)
                .eventId("evt-fail")
                .build();
        EventProcessingRecord failed = dispatcher.dispatch(first);
        assertEquals(EventStatus.FAILED, failed.status());
        assertTrue(failed.detail().contains("transient failure"));

        // Re-submitting the exact failed eventId stays blocked
        assertEquals(EventStatus.FAILED, dispatcher.dispatch(first).status());

        // Submitting a new eventId for the document succeeds because key was released on failure
        PlatformEvent retry = PlatformEvent.builder(EventType.DOCUMENT_DISCOVERED, "watcher", payload)
                .eventId("evt-retry")
                .build();
        assertEquals(EventStatus.COMPLETED, dispatcher.dispatch(retry).status());
        assertEquals(2, attempts.get());
    }
}
