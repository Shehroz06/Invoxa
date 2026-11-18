package docagent.ingest;

import docagent.TestDocs;
import docagent.agent.Orchestrator;
import docagent.agent.OrchestratorDependencies;
import docagent.agent.PipelineSession;
import docagent.agent.PolicySet;
import docagent.agent.RunReport;
import docagent.event.EventType;
import docagent.event.FilePayload;
import docagent.event.PlatformEvent;
import docagent.model.ExtractionResult;
import docagent.model.Status;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** OCR path of the loader, with a fake engine (the live Tesseract check is in docs/ocr.md). */
public class OcrLoaderTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    /** Pretends to read every page as the given text and counts calls. */
    static final class FakeOcr implements OcrEngine {
        final String text;
        final AtomicInteger calls = new AtomicInteger();

        FakeOcr(String text) {
            this.text = text;
        }

        @Override
        public String name() {
            return "fake-ocr";
        }

        @Override
        public String recognize(BufferedImage page) {
            calls.incrementAndGet();
            assertTrue("page is rendered at a readable size", page.getWidth() > 300);
            return text;
        }
    }

    private static String acmeText() throws IOException {
        return Files.readString(TestDocs.SOURCES.resolve("invoice_acme_1001.txt"));
    }

    private static BufferedImage picture() {
        BufferedImage img = new BufferedImage(1240, 1754, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, img.getWidth(), img.getHeight());
        g.setColor(Color.BLACK);
        g.fillRect(100, 100, 600, 40);                 // "ink", not text
        g.dispose();
        return img;
    }

    /** A PDF whose single page is only a picture, like a scanner produces. */
    private Path scannedPdf(String name) throws IOException {
        Path file = tmp.getRoot().toPath().resolve(name);
        try (PDDocument pdf = new PDDocument()) {
            PDPage page = new PDPage();
            pdf.addPage(page);
            PDImageXObject img = LosslessFactory.createFromImage(pdf, picture());
            try (PDPageContentStream cs = new PDPageContentStream(pdf, page)) {
                cs.drawImage(img, 0, 0, page.getMediaBox().getWidth(), page.getMediaBox().getHeight());
            }
            pdf.save(file.toFile());
        }
        return file;
    }

    private Path png(String name) throws IOException {
        Path file = tmp.getRoot().toPath().resolve(name);
        ImageIO.write(picture(), "png", file.toFile());
        return file;
    }

    @Test
    public void scannedPdfIsReadByOcr() throws Exception {
        FakeOcr ocr = new FakeOcr(acmeText());
        DocumentLoader.Loaded l = new DocumentLoader(Optional.of(ocr)).loadDetailed(scannedPdf("scan_1001.pdf"));
        assertEquals(1, ocr.calls.get());
        assertEquals(1, l.ocrPages());
        assertEquals(Optional.of("fake-ocr"), l.ocrEngine());
        assertEquals("scan_1001", l.document().id());
        assertTrue(l.document().pages().get(0).contains("Invoice No: INV-1001"));
    }

    @Test
    public void imagesAreReadByOcr() throws Exception {
        FakeOcr ocr = new FakeOcr(acmeText());
        DocumentLoader.Loaded l = new DocumentLoader(Optional.of(ocr)).loadDetailed(png("photo_1001.png"));
        assertEquals(1, l.ocrPages());
        assertTrue(l.document().pages().get(0).contains("Total"));
    }

    @Test
    public void pdfsWithTextNeverCallOcr() throws Exception {
        FakeOcr ocr = new FakeOcr("should not be used");
        Path pdf = Path.of("samples", "inbox", "invoice_acme_1001.pdf");
        DocumentLoader.Loaded l = new DocumentLoader(Optional.of(ocr)).loadDetailed(pdf);
        assertEquals(0, ocr.calls.get());
        assertEquals(0, l.ocrPages());
        assertEquals(Optional.empty(), l.ocrEngine());
    }

    @Test
    public void withoutOcrScansFailWithAClearMessage() throws Exception {
        DocumentLoader plain = new DocumentLoader();
        assertFalse(plain.ocrAvailable());
        try {
            plain.load(scannedPdf("scan.pdf"));
            fail();
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("install Tesseract"));
        }
        try {
            plain.load(png("photo.png"));
            fail();
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("without OCR"));
        }
    }

    @Test
    public void unreadableScansAndFakeImagesAreRejected() throws Exception {
        try {
            new DocumentLoader(Optional.of(new FakeOcr("  \n "))).load(scannedPdf("blank.pdf"));
            fail();
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("OCR found no readable text"));
        }
        Path fake = tmp.getRoot().toPath().resolve("fake.png");
        Files.writeString(fake, "MZ not an image");
        try {
            new DocumentLoader(Optional.of(new FakeOcr("x"))).load(fake);
            fail();
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("not a readable image"));
        }
    }

    @Test
    public void ocrEngineFailureIsReportedNotHidden() throws Exception {
        OcrEngine broken = new OcrEngine() {
            @Override
            public String name() {
                return "broken";
            }

            @Override
            public String recognize(BufferedImage page) throws IOException {
                throw new IOException("OCR timed out after 120 s");
            }
        };
        try {
            new DocumentLoader(Optional.of(broken)).load(png("x.png"));
            fail();
        } catch (IOException e) {
            assertTrue(e.getMessage().contains("timed out"));
        }
    }

    @Test
    public void scannedInvoiceGoesThroughTheWholePipelineAndIsAudited() throws Exception {
        Path scan = scannedPdf("scan_acme.pdf");
        Orchestrator o = new Orchestrator(OrchestratorDependencies.builder()
                .loader(new DocumentLoader(Optional.of(new FakeOcr(acmeText())))).build());
        RunReport r;
        try (PipelineSession s = o.startSession(1, 500_000L, 8, new PolicySet(TestDocs.realPolicies()), e -> { })) {
            s.dispatch(PlatformEvent.create(EventType.DOCUMENT_UPLOADED, "test", new FilePayload(scan, "scan_acme")));
            r = s.awaitReport();
        }
        assertEquals(1, r.results().size());
        ExtractionResult res = r.results().get(0);
        assertEquals(Status.APPROVED, res.status());
        assertTrue(r.audit().stream().anyMatch(e -> e.kind().equals("OCR_APPLIED")
                && e.docId().equals("scan_acme") && e.detail().contains("1 of 1 page(s) read by OCR (fake-ocr)")));
    }

    @Test
    public void tesseractLanguageListIsValidated() {
        try {
            TesseractOcr.find(Optional.of("tesseract"), "eng; rm -rf /");
            fail();
        } catch (IllegalArgumentException expected) {
            // expected: the language list is passed to a process
        }
        assertTrue(TesseractOcr.find(Optional.of(tmp.getRoot().toPath().resolve("no-such.exe").toString()), "eng").isEmpty());
    }

    @Test
    public void anOcrMisreadIsSentToAPersonEvenWhenThePolicyWouldApprove() throws Exception {
        // "1" read as "i": on a typed PDF this is only a format warning and the invoice is approved
        String misread = acmeText().replace("INV-1001", "INV-i001");
        Path typed = tmp.getRoot().toPath().resolve("typed_acme.txt");
        Files.writeString(typed, misread);
        Path scan = scannedPdf("scan_acme_misread.pdf");
        Orchestrator o = new Orchestrator(OrchestratorDependencies.builder()
                .loader(new DocumentLoader(Optional.of(new FakeOcr(misread)))).build());
        // separate sessions, so the two copies are not flagged as a duplicate invoice of each other
        ExtractionResult typedResult = runOne(o, typed, "typed_acme").results().get(0);
        RunReport r = runOne(o, scan, "scan_acme");
        ExtractionResult scanResult = r.results().get(0);
        assertEquals(Status.APPROVED, typedResult.status());
        assertEquals(Status.NEEDS_REVIEW, scanResult.status());
        assertTrue(scanResult.escalations().get(0).startsWith("Read by OCR from a scan"));
        assertTrue(r.audit().stream().anyMatch(e -> e.kind().equals("OCR_REVIEW") && e.docId().equals("scan_acme")));
        assertEquals(1, r.reviews().size());
    }

    private static RunReport runOne(Orchestrator o, Path file, String id) throws Exception {
        try (PipelineSession s = o.startSession(1, 500_000L, 8, new PolicySet(TestDocs.realPolicies()), e -> { })) {
            s.dispatch(PlatformEvent.create(EventType.DOCUMENT_UPLOADED, "test", new FilePayload(file, id)));
            return s.awaitReport();
        }
    }

    @Test
    public void documentRecordRemembersOcrPages() {
        docagent.model.DocumentRecord d = new docagent.model.DocumentRecord("x", "x.pdf", java.util.List.of("a", "b"),
                java.time.Instant.EPOCH, 1);
        assertEquals(1, d.ocrPages());
        assertEquals(1, d.withReceivedAt(java.time.Instant.now()).ocrPages());
        assertEquals(0, new docagent.model.DocumentRecord("x", "x.pdf", java.util.List.of("a"), java.time.Instant.EPOCH).ocrPages());
        try {
            new docagent.model.DocumentRecord("x", "x.pdf", java.util.List.of("a"), java.time.Instant.EPOCH, 2);
            fail();
        } catch (IllegalArgumentException expected) {
            // more OCR pages than pages
        }
    }

    @Test
    public void tsvIsTurnedBackIntoLinesAndScoredByConfidentText() {
        String tsv = "level\tpage_num\tblock_num\tpar_num\tline_num\tword_num\tleft\ttop\twidth\theight\tconf\ttext\n"
                + "5\t1\t1\t1\t1\t1\t0\t0\t1\t1\t96\tInvoice\n"
                + "5\t1\t1\t1\t1\t2\t0\t0\t1\t1\t91\tNo:\n"
                + "5\t1\t1\t1\t2\t1\t0\t0\t1\t1\t30\tgarbage\n"
                + "5\t1\t2\t1\t1\t1\t0\t0\t1\t1\t90\tTotal\n";
        TesseractOcr.Reading r = TesseractOcr.parseTsv(tsv);
        assertEquals("Invoice No:\ngarbage\n\nTotal", r.text());
        assertEquals(7 * 0.96 + 3 * 0.91 + 5 * 0.90, r.confidence(), 1e-9);   // "garbage" (30%) does not count
    }
}