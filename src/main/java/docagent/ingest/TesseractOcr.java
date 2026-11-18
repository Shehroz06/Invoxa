package docagent.ingest;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * OCR with the Tesseract command-line program (https://github.com/tesseract-ocr/tesseract), run as
 * a separate process: {@code tesseract page.png stdout -l eng --psm 3}.
 *
 * <p>Nothing leaves the computer. Each call writes the page to its own temporary PNG, which is
 * deleted afterwards, so concurrent calls never share files.
 *
 * <p>Thread safety: immutable.
 */
public final class TesseractOcr implements OcrEngine {

    /** Where the Windows installer puts it. */
    static final Path WINDOWS_DEFAULT = Path.of("C:\\Program Files\\Tesseract-OCR\\tesseract.exe");

    private final String executable;
    private final String languages;
    private final long timeoutSeconds;
    private final String version;

    private TesseractOcr(String executable, String languages, long timeoutSeconds, String version) {
        this.executable = executable;
        this.languages = languages;
        this.timeoutSeconds = timeoutSeconds;
        this.version = version;
    }

    /**
     * Finds a working Tesseract.
     *
     * @param configured path from DOCAGENT_TESSERACT_PATH, if set
     * @param languages  Tesseract language codes, e.g. "eng" or "eng+urd"; letters, digits, '+' and '_' only
     * @return the engine, or empty if Tesseract is not installed or does not run
     */
    public static Optional<TesseractOcr> find(Optional<String> configured, String languages) {
        if (!languages.matches("[A-Za-z0-9_+]{2,64}")) {
            throw new IllegalArgumentException("bad OCR language list: " + languages);
        }
        List<String> candidates = new ArrayList<>();
        configured.filter(s -> !s.isBlank()).ifPresent(candidates::add);
        if (configured.isEmpty() || configured.get().isBlank()) {
            if (Files.isRegularFile(WINDOWS_DEFAULT)) {
                candidates.add(WINDOWS_DEFAULT.toString());
            }
            candidates.add("tesseract");
        }
        for (String exe : candidates) {
            Optional<String> v = versionOf(exe);
            if (v.isPresent()) {
                return Optional.of(new TesseractOcr(exe, languages, 120, v.get()));
            }
        }
        return Optional.empty();
    }

    private static Optional<String> versionOf(String exe) {
        try {
            Process p = new ProcessBuilder(exe, "--version").redirectErrorStream(true).start();
            String out = readAll(p.getInputStream());
            if (!p.waitFor(15, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return Optional.empty();
            }
            if (p.exitValue() != 0) {
                return Optional.empty();
            }
            String first = out.lines().findFirst().orElse("tesseract").strip();
            return Optional.of(first.isEmpty() ? "tesseract" : first);
        } catch (IOException e) {
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    @Override
    public String name() {
        return version;
    }

    /**
     * Reads the page four ways and keeps the reading with the most confidently read text:
     * cleaned black-and-white (local threshold, straightened) with automatic layout, the same
     * image read as one text block, the straightened original grey image (Tesseract's own
     * thresholding), and a one-threshold black-and-white version for flat scans. Cleanup that helps a shadowed phone photo can hurt a clean scan and vice
     * versa, so the choice is measured per page instead of fixed.
     */
    @Override
    public String recognize(BufferedImage page) throws IOException {
        Objects.requireNonNull(page, "page");
        // straighten the original first, then threshold: rotating a black-and-white image roughens strokes
        double angle = OcrCleanup.skewAngle(OcrCleanup.binarize(page));
        BufferedImage straight = OcrCleanup.rotate(page, angle);
        BufferedImage cleaned = OcrCleanup.binarize(straight);
        Reading best = null;
        for (Reading r : new Reading[]{run(cleaned, "3"), run(cleaned, "6"), run(straight, "3"),
                run(OcrCleanup.binarizeGlobal(straight), "3")}) {
            if (best == null || r.confidence() > best.confidence()) {
                best = r;
            }
        }
        return OcrCleanup.normalizeText(best.text());
    }

    /** @param text recognized text  @param confidence amount of confidently read text: characters of words with confidence >= 50, each weighted by its confidence. A reading that skips hard lines scores lower, unlike a plain average. */
    record Reading(String text, double confidence) {
    }

    private Reading run(BufferedImage image, String psm) throws IOException {
        Path png = Files.createTempFile("invoxa-ocr-", ".png");
        try {
            ImageIO.write(image, "png", png.toFile());
            Process p = new ProcessBuilder(executable, png.toString(), "stdout", "-l", languages, "--psm", psm, "tsv")
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            // read stdout on another thread so a large page cannot fill the pipe and block
            CompletableFuture<String> out = CompletableFuture.supplyAsync(() -> {
                try {
                    return readAll(p.getInputStream());
                } catch (IOException e) {
                    return "";
                }
            });
            if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new IOException("OCR timed out after " + timeoutSeconds + " s");
            }
            if (p.exitValue() != 0) {
                throw new IOException("OCR failed (tesseract exit code " + p.exitValue()
                        + "; is the '" + languages + "' language installed?)");
            }
            return parseTsv(out.get(10, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("OCR interrupted", e);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new IOException("OCR output could not be read", e);
        } finally {
            Files.deleteIfExists(png);
        }
    }

    /**
     * Rebuilds text from Tesseract's TSV output (one row per word with block/paragraph/line
     * numbers and a confidence), and averages the confidence.
     */
    static Reading parseTsv(String tsv) {
        StringBuilder text = new StringBuilder();
        String lastLine = null;
        String lastPar = null;
        double weighted = 0;

        for (String row : tsv.split("\r?\n")) {
            String[] c = row.split("\t", -1);
            if (c.length < 12 || !c[0].equals("5")) {
                continue;                              // header, page/block/line rows
            }
            String word = c[11].strip();
            if (word.isEmpty()) {
                continue;
            }
            double conf;
            try {
                conf = Double.parseDouble(c[10]);
            } catch (NumberFormatException e) {
                continue;
            }
            String par = c[2] + "." + c[3];
            String line = par + "." + c[4];
            if (lastLine == null) {
                // first word
            } else if (!par.equals(lastPar)) {
                text.append("\n\n");
            } else if (!line.equals(lastLine)) {
                text.append('\n');
            } else {
                text.append(' ');
            }
            text.append(word);
            lastLine = line;
            lastPar = par;
            if (conf >= 50) {
                weighted += conf / 100.0 * word.length();   // confident characters
            }
        }
        return new Reading(text.toString(), weighted);
    }
    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        in.transferTo(buf);
        return buf.toString(StandardCharsets.UTF_8);
    }

    @Override
    public String toString() {
        return "TesseractOcr[" + version + ", " + languages + "]";
    }
}
