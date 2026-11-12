package docagent.model;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Immutable snapshot of one incoming document: the "telemetry record" the agents ingest.
 * It holds the text of every page and, derived from it, the list of lines with the page
 * each line is on.
 */
public final class DocumentRecord {

    private final String id;
    private final String source;
    private final List<String> pages;
    private final List<String> lines;
    private final List<Integer> pageOfLine;
    private final Instant receivedAt;
    private final int ocrPages;

    // Abstraction function:
    //   AF(id, source, pages, lines, pageOfLine, receivedAt) = the document called `id`, read from
    //       `source` at time `receivedAt`, whose i-th page (0-based) has text pages[i]. Line n
    //       (1-based) of the document is lines[n-1] and sits on page pageOfLine[n-1].
    // Representation invariant:
    //   id and source non-blank; receivedAt != null; pages non-empty
    //   lines is the concatenation of every page's text split at line breaks
    //   lines.size() == pageOfLine.size(); every pageOfLine element is in [1, pages.size()]
    //   and the sequence pageOfLine is non-decreasing
    //   0 <= ocrPages <= pages.size()
    // Safety from rep exposure:
    //   The constructor copies the caller's page list (defensive copy), so later changes to
    //   the caller's list cannot reach this object. pages, lines and pageOfLine are
    //   unmodifiable lists that only this object references, so returning them is safe.
    //   Strings, Integers and Instant are immutable.

    /**
     * @param id         short identifier of the document (e.g. the file name without extension); non-blank
     * @param source     where the document came from (e.g. a file path); non-blank
     * @param pages      the text of each page in order; requires at least one page and no null page.
     *                   The list is copied, so the caller may change it afterwards.
     * @param receivedAt when the document arrived; not null
     * @throws IllegalArgumentException if id or source is blank, or pages is empty
     * @throws NullPointerException     if any argument or any page is null
     */
    public DocumentRecord(String id, String source, List<String> pages, Instant receivedAt) {
        this(id, source, pages, receivedAt, 0);
    }

    /**
     * As above, also recording how many pages were read by OCR (their text came from a picture
     * and may contain misread characters).
     *
     * @param ocrPages number of OCR'd pages, 0..pages.size()
     */
    public DocumentRecord(String id, String source, List<String> pages, Instant receivedAt, int ocrPages) {
        this.id = nonBlank(id, "id");
        this.source = nonBlank(source, "source");
        this.receivedAt = Objects.requireNonNull(receivedAt, "receivedAt");
        Objects.requireNonNull(pages, "pages");
        List<String> pageCopy = new ArrayList<>(pages);           // defensive copy
        if (pageCopy.isEmpty()) {
            throw new IllegalArgumentException("a document needs at least one page");
        }
        List<String> lineList = new ArrayList<>();
        List<Integer> pageList = new ArrayList<>();
        for (int p = 0; p < pageCopy.size(); p++) {
            String text = Objects.requireNonNull(pageCopy.get(p), "page " + (p + 1));
            for (String line : text.split("\\R", -1)) {
                lineList.add(line);
                pageList.add(p + 1);
            }
        }
        this.pages = Collections.unmodifiableList(pageCopy);
        this.lines = Collections.unmodifiableList(lineList);
        this.pageOfLine = Collections.unmodifiableList(pageList);
        if (ocrPages < 0 || ocrPages > pageCopy.size()) {
            throw new IllegalArgumentException("ocrPages must be 0.." + pageCopy.size());
        }
        this.ocrPages = ocrPages;
        assert checkRep();
    }

    private static String nonBlank(String s, String what) {
        Objects.requireNonNull(s, what);
        if (s.isBlank()) {
            throw new IllegalArgumentException(what + " is blank");
        }
        return s;
    }

    private boolean checkRep() {
        if (pages.isEmpty() || lines.size() != pageOfLine.size()) {
            throw new AssertionError("DocumentRecord: lines and page index disagree");
        }
        if (ocrPages < 0 || ocrPages > pages.size()) {
            throw new AssertionError("DocumentRecord: bad OCR page count");
        }
        int previous = 1;
        for (int page : pageOfLine) {
            if (page < previous || page > pages.size()) {
                throw new AssertionError("DocumentRecord: bad page index " + page);
            }
            previous = page;
        }
        return true;
    }

    /** @return how many pages were read by OCR (0 for documents with a text layer) */
    public int ocrPages() {
        return ocrPages;
    }

    /** @return a copy marked as having that many OCR'd pages */
    public DocumentRecord withOcrPages(int count) {
        return new DocumentRecord(id, source, pages, receivedAt, count);
    }

    /** @return the document's identifier */
    public String id() {
        return id;
    }

    /** @return where the document came from */
    public String source() {
        return source;
    }

    /** @return when the document arrived */
    public Instant receivedAt() {
        return receivedAt;
    }

    /** @return the text of each page, in order; unmodifiable */
    public List<String> pages() {
        return pages;
    }

    /** @return the number of pages, at least 1 */
    public int pageCount() {
        return pages.size();
    }

    /** @return every line of the document in order; unmodifiable */
    public List<String> lines() {
        return lines;
    }

    /** @return the number of lines */
    public int lineCount() {
        return lines.size();
    }

    /**
     * @param n a 1-based line number; requires 1 <= n <= lineCount()
     * @return the text of line n
     * @throws IndexOutOfBoundsException if n is out of range
     */
    public String line(int n) {
        Objects.checkIndex(n - 1, lines.size());
        return lines.get(n - 1);
    }

    /**
     * @param n a 1-based line number; requires 1 <= n <= lineCount()
     * @return the 1-based page that line n is on
     * @throws IndexOutOfBoundsException if n is out of range
     */
    public int pageOf(int n) {
        Objects.checkIndex(n - 1, pageOfLine.size());
        return pageOfLine.get(n - 1);
    }

    /** @return all lines joined with '\n' */
    public String fullText() {
        return String.join("\n", lines);
    }

    /**
     * @param when the new arrival time; not null
     * @return a document equal to this one except that it arrived at `when`
     */
    public DocumentRecord withReceivedAt(Instant when) {
        return new DocumentRecord(id, source, pages, when, ocrPages);
    }

    @Override
    public String toString() {
        return id + " (" + pages.size() + " page(s), " + lines.size() + " lines)";
    }
}
