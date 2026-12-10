package docagent.trigger;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;

/**
 * Shared validation and sanitization helpers for document files across triggers.
 */
public final class SupportedDocuments {

    private SupportedDocuments() {
    }

    /**
     * @param fileName file name or path string
     * @return true if the extension is .pdf, .txt or an image type read by OCR (case-insensitive)
     */
    public static boolean isSupportedFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return false;
        }
        String lower = fileName.toLowerCase(Locale.ROOT);
        return lower.endsWith(".pdf") || lower.endsWith(".txt") || docagent.ingest.DocumentLoader.isImage(lower);
    }

    /**
     * @param path file path; not null
     * @return true if the file name has a supported extension and is not a hidden/temp file
     */
    public static boolean isSupportedPath(Path path) {
        Objects.requireNonNull(path, "path");
        Path fileName = path.getFileName();
        if (fileName == null) {
            return false;
        }
        String name = fileName.toString();
        if (name.startsWith(".") || name.endsWith(".tmp") || name.endsWith(".part") || name.endsWith(".crdownload")) {
            return false;
        }
        return isSupportedFileName(name);
    }

    /**
     * Strips any directory components and rejects unsafe characters from an uploaded filename.
     *
     * @param rawName client-supplied filename
     * @return safe base filename
     * @throws IllegalArgumentException if blank, unsafe, or unsupported extension
     */
    public static String sanitizeFilename(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            throw new IllegalArgumentException("filename must not be blank");
        }
        String normalized = rawName.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        String base = (slash >= 0 ? normalized.substring(slash + 1) : normalized).strip();
        if (base.isBlank() || base.equals(".") || base.equals("..") || base.contains("..")) {
            throw new IllegalArgumentException("invalid filename: " + rawName);
        }
        if (!isSupportedFileName(base)) {
            throw new IllegalArgumentException("unsupported file type (allowed: .pdf, .txt, .png, .jpg, .jpeg, .tif, .tiff): " + base);
        }
        return base.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /**
     * Validates a caller-provided document id or derives a base stem from a sanitized filename.
     */
    public static String sanitizeDocumentId(String docId) {
        if (docId == null || docId.isBlank()) {
            throw new IllegalArgumentException("documentId must not be blank");
        }
        String trimmed = docId.strip();
        if (!trimmed.matches("[A-Za-z0-9._-]{1,120}")) {
            throw new IllegalArgumentException("invalid documentId: " + docId);
        }
        return trimmed;
    }

    /**
     * @param sanitizedFilename a filename already passed through {@link #sanitizeFilename(String)}
     * @return filename stem without extension
     */
    public static String stemOf(String sanitizedFilename) {
        int dot = sanitizedFilename.lastIndexOf('.');
        return dot > 0 ? sanitizedFilename.substring(0, dot) : sanitizedFilename;
    }
}
