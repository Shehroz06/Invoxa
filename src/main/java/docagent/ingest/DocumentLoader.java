package docagent.ingest;

import docagent.model.DocumentRecord;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Reads documents into DocumentRecords:
 * <ul>
 *   <li>.txt - pages separated by form feed characters;</li>
 *   <li>.pdf - the text layer via Apache PDFBox; a page with (almost) no text is a scan, and is
 *       rendered at 300 DPI and read by OCR when an engine is configured;</li>
 *   <li>.png .jpg .jpeg .tif .tiff - photos and scans, always read by OCR (each TIFF frame is a page).</li>
 * </ul>
 *
 * <p>Thread safety: immutable; each call opens its own files.
 */
public final class DocumentLoader {

    /** Image types read by OCR. */
    public static final Set<String> IMAGE_EXTENSIONS = Set.of(".png", ".jpg", ".jpeg", ".tif", ".tiff");

    /** A PDF page with fewer letters/digits than this is treated as a scan. */
    static final int MIN_TEXT_CHARS = 20;
    static final int OCR_DPI = 300;
    /** Refuse absurd page counts so one file cannot occupy an agent for hours. */
    static final int MAX_OCR_PAGES = 50;

    /**
     * @param document  the loaded document
     * @param ocrPages  how many pages were read by OCR (0 if none)
     * @param ocrEngine the engine used, if any page was read by OCR
     */
    public record Loaded(DocumentRecord document, int ocrPages, Optional<String> ocrEngine) {
        public Loaded {
            Objects.requireNonNull(document, "document");
            Objects.requireNonNull(ocrEngine, "ocrEngine");
            if (ocrPages < 0 || ocrPages > document.pages().size() || (ocrPages > 0) != ocrEngine.isPresent()) {
                throw new IllegalArgumentException("inconsistent OCR info");
            }
        }
    }

    private final Optional<OcrEngine> ocr;

    /** A loader without OCR: scanned documents are reported as needing OCR. */
    public DocumentLoader() {
        this(Optional.empty());
    }

    /** @param ocr the OCR engine for scans and images, if available */
    public DocumentLoader(Optional<OcrEngine> ocr) {
        this.ocr = Objects.requireNonNull(ocr, "ocr");
    }

    /** @return true if scans and images can be read */
    public boolean ocrAvailable() {
        return ocr.isPresent();
    }

    /** @return the OCR engine's name, if any */
    public Optional<String> ocrName() {
        return ocr.map(OcrEngine::name);
    }

    /**
     * @param file a supported file; not null
     * @return the document, with id = file name without extension
     * @throws IOException if the file cannot be read, is not a supported type, is a damaged file,
     *                     or has no text (e.g. a scan while OCR is not installed)
     */
    public DocumentRecord load(Path file) throws IOException {
        return loadDetailed(file).document();
    }

    /**
     * Like {@link #load}, also reporting which pages were read by OCR.
     *
     * @param file a supported file; not null
     * @return the document and OCR details
     * @throws IOException as for {@link #load}
     */
    public Loaded loadDetailed(Path file) throws IOException {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        List<String> pages;
        int[] ocrCount = {0};
        if (name.endsWith(".txt")) {
            pages = Arrays.asList(Files.readString(file, StandardCharsets.UTF_8).split("\f", -1));
        } else if (name.endsWith(".pdf")) {
            pages = pdfPages(file, ocrCount);
        } else if (isImage(name)) {
            pages = imagePages(file, ocrCount);
        } else {
            throw new IOException("unsupported file type: " + file.getFileName());
        }
        if (pages.isEmpty() || pages.stream().allMatch(String::isBlank)) {
            throw new IOException(ocrCount[0] > 0
                    ? "OCR found no readable text in " + file.getFileName() + " (blank, blurred or handwritten?)"
                    : "no text found in " + file.getFileName() + " (scanned document; install Tesseract OCR, see docs/ocr.md)");
        }
        DocumentRecord doc = new DocumentRecord(idOf(file), file.toString(), pages, Instant.now(), ocrCount[0]);
        return new Loaded(doc, ocrCount[0], ocrCount[0] > 0 ? ocr.map(OcrEngine::name) : Optional.empty());
    }

    /**
     * @param file a file path
     * @return the file name without its extension
     */
    public static String idOf(Path file) {
        String n = file.getFileName().toString();
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    /** @return true if the (lower-case) name ends with an image extension */
    public static boolean isImage(String lowerName) {
        return IMAGE_EXTENSIONS.stream().anyMatch(lowerName::endsWith);
    }

    static boolean looksScanned(String pageText) {
        return pageText.codePoints().filter(Character::isLetterOrDigit).count() < MIN_TEXT_CHARS;
    }

    private List<String> pdfPages(Path file, int[] ocrCount) throws IOException {
        try (PDDocument pdf = Loader.loadPDF(file.toFile())) {
            PDFTextStripper stripper = new PDFTextStripper();
            PDFRenderer renderer = null;
            List<String> pages = new ArrayList<>();
            for (int i = 1; i <= pdf.getNumberOfPages(); i++) {
                stripper.setStartPage(i);
                stripper.setEndPage(i);
                String text = stripper.getText(pdf);
                if (looksScanned(text) && ocr.isPresent()) {
                    checkOcrLimit(ocrCount[0] + 1, file);
                    if (renderer == null) {
                        renderer = new PDFRenderer(pdf);
                    }
                    BufferedImage image = scanImage(pdf.getPage(i - 1))
                            .orElse(renderer.renderImageWithDPI(i - 1, OCR_DPI, ImageType.GRAY));
                    String read = ocr.get().recognize(image);
                    ocrCount[0]++;
                    text = text.isBlank() ? read : text + "\n" + read;
                }
                pages.add(text);
            }
            return pages;
        }
    }

    /**
     * A scanner usually stores each page as one picture. OCR on that picture at its own
     * resolution is sharper than on a re-rendered (resampled) page.
     *
     * @return the page's only image, if it has exactly one of at least 1000 px width
     */
    private static Optional<BufferedImage> scanImage(org.apache.pdfbox.pdmodel.PDPage page) throws IOException {
        org.apache.pdfbox.pdmodel.PDResources res = page.getResources();
        if (res == null) {
            return Optional.empty();
        }
        org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject only = null;
        for (org.apache.pdfbox.cos.COSName n : res.getXObjectNames()) {
            if (res.getXObject(n) instanceof org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject img) {
                if (only != null) {
                    return Optional.empty();
                }
                only = img;
            }
        }
        if (only == null || only.getWidth() < 1000) {
            return Optional.empty();
        }
        return Optional.ofNullable(only.getImage());
    }

    private List<String> imagePages(Path file, int[] ocrCount) throws IOException {
        if (ocr.isEmpty()) {
            throw new IOException("cannot read image " + file.getFileName()
                    + " without OCR (install Tesseract OCR, see docs/ocr.md)");
        }
        List<String> pages = new ArrayList<>();
        try (ImageInputStream in = ImageIO.createImageInputStream(file.toFile())) {
            Iterator<ImageReader> readers = in == null ? null : ImageIO.getImageReaders(in);
            if (readers == null || !readers.hasNext()) {
                throw new IOException("not a readable image: " + file.getFileName());
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in);
                int frames = reader.getNumImages(true);
                checkOcrLimit(frames, file);
                for (int i = 0; i < frames; i++) {
                    pages.add(ocr.get().recognize(reader.read(i)));
                    ocrCount[0]++;
                }
            } catch (IllegalArgumentException | IllegalStateException e) {
                throw new IOException("damaged image " + file.getFileName() + ": " + e.getMessage(), e);
            } finally {
                reader.dispose();
            }
        }
        return pages;
    }

    private static void checkOcrLimit(int pages, Path file) throws IOException {
        if (pages > MAX_OCR_PAGES) {
            throw new IOException(file.getFileName() + " has more than " + MAX_OCR_PAGES + " scanned pages");
        }
    }
}
