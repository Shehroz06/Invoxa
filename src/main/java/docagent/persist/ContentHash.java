package docagent.persist;

import docagent.model.DocumentRecord;

/** Content fingerprint used to recognise the same document after a restart. */
public final class ContentHash {

    private ContentHash() {
    }

    /** @return hex SHA-256 of the document's text */
    public static String of(DocumentRecord doc) {
        return Rows.hash(doc.pages());
    }
}
