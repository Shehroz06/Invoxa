package docagent.google;

import docagent.ai.Json;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * {@link GmailClient} over the Gmail REST API v1 (users.messages.list / get / attachments.get /
 * send). Only read and send calls are made; nothing in the mailbox is modified or deleted.
 */
public final class GmailRestClient implements GmailClient {

    /** Default API root. */
    public static final String DEFAULT_BASE = "https://gmail.googleapis.com/gmail/v1/users/";

    private final GoogleApi api;
    private final String base;

    /**
     * @param api     authorized API helper; not null
     * @param mailbox mailbox user id, normally "me"; not blank
     * @param root    API root (tests point it elsewhere); not null
     */
    public GmailRestClient(GoogleApi api, String mailbox, String root) {
        this.api = Objects.requireNonNull(api, "api");
        if (mailbox == null || mailbox.isBlank()) {
            throw new IllegalArgumentException("mailbox must not be blank");
        }
        this.base = root + GoogleApi.enc(mailbox);
    }

    /** Uses the real API root. */
    public GmailRestClient(GoogleApi api, String mailbox) {
        this(api, mailbox, DEFAULT_BASE);
    }

    @Override
    public List<String> listMessageIds(String query, int maxResults) throws GoogleApiException {
        Map<String, Object> r = api.getJson(base + "/messages?q=" + GoogleApi.enc(query)
                + "&maxResults=" + Math.max(1, Math.min(500, maxResults)), "list Gmail messages");
        List<String> ids = new ArrayList<>();
        for (Object m : Json.asArray(r.get("messages")).orElse(List.of())) {
            Json.asObject(m).flatMap(o -> Json.asString(o.get("id"))).ifPresent(ids::add);
        }
        return List.copyOf(ids);
    }

    @Override
    public Message getMessage(String messageId) throws GoogleApiException {
        Map<String, Object> r = api.getJson(base + "/messages/" + GoogleApi.enc(messageId) + "?format=full",
                "read Gmail message");
        Map<String, Object> payload = Json.asObject(r.get("payload")).orElse(Map.of());
        String from = "";
        String subject = "";
        for (Object h : Json.asArray(payload.get("headers")).orElse(List.of())) {
            Map<String, Object> hm = Json.asObject(h).orElse(Map.of());
            String name = Json.asString(hm.get("name")).orElse("");
            String value = Json.asString(hm.get("value")).orElse("");
            if (name.equalsIgnoreCase("From")) {
                from = value;
            } else if (name.equalsIgnoreCase("Subject")) {
                subject = value;
            }
        }
        List<Attachment> attachments = new ArrayList<>();
        collect(payload, attachments, 0);
        long millis = Json.asString(r.get("internalDate")).map(Long::parseLong).orElse(0L);
        return new Message(Json.asString(r.get("id")).orElse(messageId), Json.asString(r.get("threadId")).orElse(""),
                from, subject, Instant.ofEpochMilli(millis), attachments);
    }

    /**
     * @return true for a picture shown inside the email body (newsletter logos, signatures):
     *         an image part marked {@code Content-Disposition: inline} or referenced by Content-ID
     */
    static boolean inlineImage(Map<String, Object> part) {
        String mime = Json.asString(part.get("mimeType")).orElse("").toLowerCase(java.util.Locale.ROOT);
        if (!mime.startsWith("image/")) {
            return false;
        }
        for (Object h : Json.asArray(part.get("headers")).orElse(List.of())) {
            Map<String, Object> header = Json.asObject(h).orElse(Map.of());
            String name = Json.asString(header.get("name")).orElse("").toLowerCase(java.util.Locale.ROOT);
            String value = Json.asString(header.get("value")).orElse("").strip().toLowerCase(java.util.Locale.ROOT);
            if (name.equals("content-id") || (name.equals("content-disposition") && value.startsWith("inline"))) {
                return true;
            }
        }
        return false;
    }

    /** Walks the MIME tree (bounded depth) and collects parts that carry a file name and attachment id. */
    private static void collect(Map<String, Object> part, List<Attachment> out, int depth) {
        if (depth > 20) {
            return;
        }
        String filename = Json.asString(part.get("filename")).orElse("");
        Map<String, Object> body = Json.asObject(part.get("body")).orElse(Map.of());
        String attachmentId = Json.asString(body.get("attachmentId")).orElse("");
        if (!filename.isBlank() && !attachmentId.isBlank() && !inlineImage(part)) {
            out.add(new Attachment(Json.asString(part.get("partId")).orElse(String.valueOf(out.size())), attachmentId,
                    filename, Json.asString(part.get("mimeType")).orElse(""), Json.asLong(body.get("size")).orElse(0L)));
        }
        for (Object child : Json.asArray(part.get("parts")).orElse(List.of())) {
            Json.asObject(child).ifPresent(c -> collect(c, out, depth + 1));
        }
    }

    @Override
    public byte[] downloadAttachment(String messageId, Attachment attachment, long maxBytes) throws GoogleApiException {
        if (attachment.size() > maxBytes) {
            throw new GoogleApiException(GoogleApiException.Kind.INVALID_RESPONSE,
                    "attachment " + attachment.filename() + " is " + attachment.size() + " bytes (limit " + maxBytes + ")", 0);
        }
        Map<String, Object> r = api.getJson(base + "/messages/" + GoogleApi.enc(messageId) + "/attachments/"
                + GoogleApi.enc(attachment.attachmentId()), "download Gmail attachment");
        String data = Json.asString(r.get("data")).orElseThrow(() -> new GoogleApiException(
                GoogleApiException.Kind.INVALID_RESPONSE, "attachment response has no data", 200));
        byte[] bytes;
        try {
            bytes = Base64.getUrlDecoder().decode(data.replace("=", ""));
        } catch (IllegalArgumentException e) {
            throw new GoogleApiException(GoogleApiException.Kind.INVALID_RESPONSE, "attachment data is not base64url", 200);
        }
        if (bytes.length > maxBytes) {
            throw new GoogleApiException(GoogleApiException.Kind.INVALID_RESPONSE,
                    "attachment larger than " + maxBytes + " bytes", 200);
        }
        return bytes;
    }

    @Override
    public String send(String to, String subject, String body) throws GoogleApiException {
        String mime = "To: " + header(to) + "\r\n"
                + "Subject: =?UTF-8?B?" + Base64.getEncoder().encodeToString(header(subject).getBytes(StandardCharsets.UTF_8)) + "?=\r\n"
                + "MIME-Version: 1.0\r\n"
                + "Content-Type: text/plain; charset=UTF-8\r\n"
                + "Content-Transfer-Encoding: base64\r\n\r\n"
                + Base64.getMimeEncoder().encodeToString(body.getBytes(StandardCharsets.UTF_8)) + "\r\n";
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(mime.getBytes(StandardCharsets.UTF_8));
        Map<String, Object> r = api.postJson(base + "/messages/send", "{\"raw\":" + Json.quote(raw) + "}",
                "send notification email");
        return Json.asString(r.get("id")).orElse("");
    }

    /** Removes CR/LF so a value cannot inject extra headers. */
    static String header(String value) {
        return value.replaceAll("[\\r\\n]+", " ").strip();
    }
}
