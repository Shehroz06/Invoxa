package docagent.google;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * The Gmail operations the platform needs. Implementations: {@link GmailRestClient} (real API) and
 * test fakes.
 */
public interface GmailClient {

    /**
     * An attachment part of an email.
     *
     * @param partId       part id inside the message (stable, unlike Gmail's attachment id)
     * @param attachmentId id used to download the bytes
     * @param filename     file name as sent (untrusted)
     * @param mimeType     declared MIME type (untrusted)
     * @param size         declared size in bytes
     */
    record Attachment(String partId, String attachmentId, String filename, String mimeType, long size) {
        /** Validates. */
        public Attachment {
            Objects.requireNonNull(partId, "partId");
            Objects.requireNonNull(attachmentId, "attachmentId");
            Objects.requireNonNull(filename, "filename");
            Objects.requireNonNull(mimeType, "mimeType");
        }
    }

    /**
     * One email with its attachment metadata.
     *
     * @param id          Gmail message id
     * @param threadId    Gmail thread id
     * @param from        From header
     * @param subject     Subject header
     * @param receivedAt  Gmail internal date
     * @param attachments attachments with a file name
     */
    record Message(String id, String threadId, String from, String subject, Instant receivedAt,
                   List<Attachment> attachments) {
        /** Validates and copies. */
        public Message {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(threadId, "threadId");
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(subject, "subject");
            Objects.requireNonNull(receivedAt, "receivedAt");
            attachments = List.copyOf(attachments);
        }
    }

    /**
     * @param query      Gmail search query, e.g. "has:attachment newer_than:7d"
     * @param maxResults at most this many ids (1-500)
     * @return message ids, newest first
     */
    List<String> listMessageIds(String query, int maxResults) throws GoogleApiException;

    /** @return the message headers and attachment metadata */
    Message getMessage(String messageId) throws GoogleApiException;

    /**
     * @param maxBytes refuse larger attachments
     * @return the attachment bytes
     */
    byte[] downloadAttachment(String messageId, Attachment attachment, long maxBytes) throws GoogleApiException;

    /**
     * Sends a plain-text email from the authorized account.
     *
     * @return the sent message id
     */
    String send(String to, String subject, String body) throws GoogleApiException;
}
