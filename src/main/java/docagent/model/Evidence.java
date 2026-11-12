package docagent.model;

import java.util.Objects;

/**
 * Immutable pointer to the place in a source document that supports an extracted value.
 * The agent keeps evidence for every field so a reviewer (or the verifier) can check
 * that the value really appears in the document.
 */
public final class Evidence {

    private final int page;
    private final int line;
    private final String snippet;

    // Abstraction function:
    //   AF(page, line, snippet) = "the value was read from line `line` of the document,
    //                              which is on page `page` and reads exactly `snippet`".
    // Representation invariant:
    //   page >= 1, line >= 1, snippet != null
    // Safety from rep exposure:
    //   All fields are private, final and immutable (int, String).

    /**
     * @param page    1-based page number; requires page >= 1
     * @param line    1-based line number counted across the whole document; requires line >= 1
     * @param snippet the exact text of that line; not null
     * @throws IllegalArgumentException if page or line is less than 1
     * @throws NullPointerException     if snippet is null
     */
    public Evidence(int page, int line, String snippet) {
        if (page < 1 || line < 1) {
            throw new IllegalArgumentException("page and line are 1-based: page=" + page + " line=" + line);
        }
        this.page = page;
        this.line = line;
        this.snippet = Objects.requireNonNull(snippet, "snippet");
        assert checkRep();
    }

    private boolean checkRep() {
        if (page < 1 || line < 1 || snippet == null) {
            throw new AssertionError("Evidence rep invariant violated");
        }
        return true;
    }

    /** @return the 1-based page number */
    public int page() {
        return page;
    }

    /** @return the 1-based line number within the whole document */
    public int line() {
        return line;
    }

    /** @return the exact text of the evidence line */
    public String snippet() {
        return snippet;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Evidence e && e.page == page && e.line == line && e.snippet.equals(snippet);
    }

    @Override
    public int hashCode() {
        return Objects.hash(page, line, snippet);
    }

    @Override
    public String toString() {
        return "p" + page + ":L" + line;
    }
}
