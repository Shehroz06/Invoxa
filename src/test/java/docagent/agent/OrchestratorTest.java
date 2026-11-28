package docagent.agent;

import docagent.TestDocs;
import docagent.ingest.SamplePdfMaker;
import docagent.model.AuditEvent;
import docagent.model.ExtractionResult;
import docagent.model.Status;
import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Concurrency and integration tests of the whole pipeline (producer thread, bounded inbox,
 * N worker threads, shared ADTs).
 *
 * Partitions: 1 worker vs 4 workers (results must be identical: scheduling must not change
 * decisions); text inbox vs PDF inbox (same decisions, plus the damaged PDF handled);
 * run budget plentiful.
 * Properties: every input file has exactly one result; audit sequence numbers are 1..n with no
 * gaps; the run never spends more than its limit.
 */
public class OrchestratorTest {

    private static RunReport run(Path inbox, int workers) throws InterruptedException {
        RunConfig cfg = new RunConfig(inbox, workers, 1_000_000, 4, 0, 5, 42);
        return new Orchestrator().run(cfg, new PolicySet(TestDocs.realPolicies()), e -> { });
    }

    private static Map<String, Status> statuses(RunReport r) {
        return r.results().stream().collect(Collectors.toMap(ExtractionResult::docId, ExtractionResult::status));
    }

    private static Map<String, String> fieldValues(RunReport r) {
        return r.results().stream().collect(Collectors.toMap(ExtractionResult::docId,
                x -> x.fields().values().stream().map(f -> f.name() + "=" + f.value().render()).collect(Collectors.joining(","))));
    }

    private static void checkInvariants(RunReport r, int files) {
        assertEquals(files, r.results().size());
        List<AuditEvent> audit = r.audit();
        for (int i = 0; i < audit.size(); i++) {
            assertEquals(i + 1, audit.get(i).seq());
        }
        assertTrue(r.spentMillis() <= r.limitMillis());
        long done = audit.stream().filter(e -> e.kind().equals("DONE") || e.kind().equals("LOAD_ERROR")).count();
        assertEquals(files, done);
    }

    @Test
    public void fourWorkersDecideExactlyLikeOneWorker() throws InterruptedException {
        int files = TestDocs.SOURCES.toFile().list((d, n) -> n.endsWith(".txt")).length;
        RunReport one = run(TestDocs.SOURCES, 1);
        RunReport four = run(TestDocs.SOURCES, 4);
        checkInvariants(one, files);
        checkInvariants(four, files);
        assertEquals(statuses(one), statuses(four));
        assertEquals(fieldValues(one), fieldValues(four));
        assertTrue(four.results().stream().map(ExtractionResult::worker).distinct().count() >= 1);
    }

    @Test
    public void pdfInboxGivesTheSameDecisionsAsTextAndSurvivesADamagedFile() throws IOException, InterruptedException {
        Path tmp = Files.createTempDirectory("docagent-pdf");
        try {
            List<Path> written = SamplePdfMaker.make(TestDocs.SOURCES, tmp);
            RunReport pdf = run(tmp, 4);
            checkInvariants(pdf, written.size());
            Map<String, Status> fromPdf = statuses(pdf);
            assertEquals(Status.NEEDS_REVIEW, fromPdf.remove("scan_corrupt_9001"));
            assertEquals(statuses(run(TestDocs.SOURCES, 2)), fromPdf);
            assertTrue(pdf.reviews().stream().anyMatch(t -> t.docId().equals("scan_corrupt_9001")));
        } finally {
            try (Stream<Path> s = Files.list(tmp)) {
                for (Path p : s.toList()) {
                    Files.deleteIfExists(p);
                }
            }
            Files.deleteIfExists(tmp);
        }
    }
}
