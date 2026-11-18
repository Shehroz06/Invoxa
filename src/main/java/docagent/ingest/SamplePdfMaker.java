package docagent.ingest;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

/**
 * Builds the demo inbox: turns every sample .txt document into a real PDF (one PDF page per
 * form-feed separated page), and adds one deliberately damaged PDF to show graceful handling.
 */
public final class SamplePdfMaker {

    private SamplePdfMaker() {
    }

    /**
     * @param sourceDir folder of .txt sample documents; not null
     * @param outDir    folder to write the PDFs into (created if needed); not null
     * @return the files written, in name order
     * @throws IOException if reading or writing fails
     */
    public static List<Path> make(Path sourceDir, Path outDir) throws IOException {
        Files.createDirectories(outDir);
        List<Path> sources;
        try (Stream<Path> s = Files.list(sourceDir)) {
            sources = s.filter(p -> p.getFileName().toString().endsWith(".txt")).sorted().toList();
        }
        List<Path> written = new ArrayList<>();
        for (Path src : sources) {
            String text = Files.readString(src, StandardCharsets.UTF_8);
            Path out = outDir.resolve(DocumentLoader.idOf(src) + ".pdf");
            writePdf(Arrays.asList(text.split("\f", -1)), out);
            written.add(out);
        }
        Path corrupt = outDir.resolve("scan_corrupt_9001.pdf");
        Files.write(corrupt, "%PDF-1.7\nthis file was damaged in transfer\n".getBytes(StandardCharsets.US_ASCII));
        written.add(corrupt);
        return written;
    }

    /**
     * @param pages text of each page (ASCII); not null
     * @param out   PDF file to write
     * @throws IOException if writing fails
     */
    public static void writePdf(List<String> pages, Path out) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.COURIER);
            for (String page : pages) {
                PDPage p = new PDPage(PDRectangle.A4);
                doc.addPage(p);
                try (PDPageContentStream cs = new PDPageContentStream(doc, p)) {
                    cs.beginText();
                    cs.setFont(font, 10);
                    cs.setLeading(13);
                    cs.newLineAtOffset(50, 790);
                    for (String line : page.split("\\R", -1)) {
                        cs.showText(line);
                        cs.newLine();
                    }
                    cs.endText();
                }
            }
            doc.save(out.toFile());
        }
    }
}
