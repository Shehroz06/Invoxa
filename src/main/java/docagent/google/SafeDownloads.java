package docagent.google;

import docagent.trigger.SupportedDocuments;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Checks and saves files that come from outside (email attachments, Drive files). Names are
 * untrusted: directory parts and unsafe characters are removed, only .pdf and .txt are accepted, the
 * content must match the type (a PDF must start with %PDF-, a text file must contain no NUL bytes),
 * and files are written atomically inside the download directory only.
 */
public final class SafeDownloads {

    private SafeDownloads() {
    }

    /**
     * @param rawName  file name as received
     * @param mimeType declared MIME type (used when the name has no extension)
     * @return a safe file name ending in .pdf or .txt, or empty if the type is not supported
     */
    public static Optional<String> safeName(String rawName, String mimeType) {
        String name = rawName == null ? "" : rawName.strip();
        if (!SupportedDocuments.isSupportedFileName(name)) {
            String mt = mimeType == null ? "" : mimeType.toLowerCase(Locale.ROOT);
            if (mt.equals("application/pdf")) {
                name = name + ".pdf";
            } else if (mt.startsWith("text/plain")) {
                name = name + ".txt";
            } else if (mt.equals("image/png")) {
                name = name + ".png";
            } else if (mt.equals("image/jpeg")) {
                name = name + ".jpg";
            } else if (mt.equals("image/tiff")) {
                name = name + ".tif";
            } else {
                return Optional.empty();
            }
        }
        try {
            return Optional.of(SupportedDocuments.sanitizeFilename(name.isBlank() ? "file" : name));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * @param safeName a name from {@link #safeName}
     * @param bytes    the content
     * @return empty if the content matches the extension, else the reason it does not
     */
    public static Optional<String> contentProblem(String safeName, byte[] bytes) {
        if (bytes.length == 0) {
            return Optional.of("file is empty");
        }
        String lower = safeName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".pdf")) {
            String head = new String(bytes, 0, Math.min(5, bytes.length), StandardCharsets.US_ASCII);
            return head.equals("%PDF-") ? Optional.empty() : Optional.of("not a PDF (missing %PDF- header)");
        }
        if (lower.endsWith(".png")) {
            return startsWith(bytes, 0x89, 'P', 'N', 'G') ? Optional.empty() : Optional.of("not a PNG image");
        }
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return startsWith(bytes, 0xFF, 0xD8, 0xFF) ? Optional.empty() : Optional.of("not a JPEG image");
        }
        if (lower.endsWith(".tif") || lower.endsWith(".tiff")) {
            return startsWith(bytes, 'I', 'I', 42, 0) || startsWith(bytes, 'M', 'M', 0, 42)
                    ? Optional.empty() : Optional.of("not a TIFF image");
        }
        for (int i = 0; i < Math.min(bytes.length, 8192); i++) {
            if (bytes[i] == 0) {
                return Optional.of("text file contains binary data");
            }
        }
        return Optional.empty();
    }

    /**
     * Builds a document id that is unique per source item and readable, e.g.
     * {@code gmail-18c2f-2-invoice_1001}.
     *
     * @param prefix   "gmail" or "drive"
     * @param sourceId message or file id
     * @param part     part id or version tag
     * @param safeName sanitized file name
     * @return an id matching {@code [A-Za-z0-9._-]{1,120}}
     */
    public static String documentId(String prefix, String sourceId, String part, String safeName) {
        String id = prefix + "-" + clean(sourceId, 16) + "-" + clean(part, 8) + "-"
                + clean(SupportedDocuments.stemOf(safeName), 60);
        return id.length() > 120 ? id.substring(0, 120) : id;
    }

    private static String clean(String s, int max) {
        String c = s.replaceAll("[^A-Za-z0-9_-]", "_");
        if (c.isEmpty()) {
            c = "x";
        }
        return c.length() > max ? c.substring(0, max) : c;
    }

    /**
     * Writes {@code bytes} to {@code dir/fileName} atomically (temp file, then move).
     *
     * @return the saved file
     * @throws IOException          if writing fails
     * @throws IllegalArgumentException if the name would leave {@code dir}
     */
    public static Path save(Path dir, String fileName, byte[] bytes) throws IOException {
        Objects.requireNonNull(dir, "dir");
        Path root = dir.toAbsolutePath().normalize();
        Path target = root.resolve(fileName).normalize();
        if (!target.getParent().equals(root)) {
            throw new IllegalArgumentException("file name escapes the download directory");
        }
        Files.createDirectories(root);
        Path tmp = Files.createTempFile(root, ".download-", ".part");
        try {
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
        return target;
    }

    private static boolean startsWith(byte[] bytes, int... magic) {
        if (bytes.length < magic.length) {
            return false;
        }
        for (int i = 0; i < magic.length; i++) {
            if ((bytes[i] & 0xFF) != magic[i]) {
                return false;
            }
        }
        return true;
    }
}
