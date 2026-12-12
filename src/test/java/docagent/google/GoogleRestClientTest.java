package docagent.google;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Gmail and Drive REST clients against scripted HTTP answers (mock Gmail / Drive retrieval).
 * Partitions: HTTP {200, 401 then 200, 401 twice, 403, 404, 429, 500}; MIME tree {flat, nested,
 * inline part without file name}; attachment {within limit, over limit}; Drive listing {one page,
 * two pages, invalid folder id}.
 */
public class GoogleRestClientTest {

    private static final String MESSAGE = """
            {"id":"m1","threadId":"t1","internalDate":"1766140000000","payload":{
              "headers":[{"name":"From","value":"billing@acme.example"},{"name":"Subject","value":"Invoice 1001"}],
              "parts":[
                {"partId":"0","mimeType":"multipart/alternative","filename":"","body":{"size":0},"parts":[
                  {"partId":"0.0","mimeType":"text/plain","filename":"","body":{"size":20,"data":"aGVsbG8"}}]},
                {"partId":"1","mimeType":"application/pdf","filename":"invoice 1001.pdf","body":{"attachmentId":"ANGjdJ_1","size":1234}},
                {"partId":"2","mimeType":"image/png","filename":"logo.png","body":{"attachmentId":"ANGjdJ_2","size":99}}
              ]}}""";

    private static GoogleApi api(ScriptedHttp http, AtomicInteger invalidations) {
        return new GoogleApi(new AccessTokenProvider() {
            @Override
            public String accessToken() {
                return "token-" + invalidations.get();
            }

            @Override
            public void invalidate() {
                invalidations.incrementAndGet();
            }
        }, http, Duration.ofSeconds(5));
    }

    @Test
    public void gmailListsReadsAndDownloads() throws Exception {
        byte[] pdf = "%PDF-1.4 test".getBytes(StandardCharsets.US_ASCII);
        ScriptedHttp http = ScriptedHttp.of(r -> {
            String u = r.uri().toString();
            if (u.contains("/messages?q=")) {
                return ScriptedHttp.json(200, "{\"messages\":[{\"id\":\"m1\"},{\"id\":\"m2\"}],\"resultSizeEstimate\":2}");
            }
            if (u.contains("/attachments/")) {
                return ScriptedHttp.json(200, "{\"data\":\"" + Base64.getUrlEncoder().encodeToString(pdf) + "\"}");
            }
            return ScriptedHttp.json(200, MESSAGE);
        });
        GmailRestClient g = new GmailRestClient(api(http, new AtomicInteger()), "me", "https://gmail.test/users/");
        assertEquals(List.of("m1", "m2"), g.listMessageIds("has:attachment", 10));
        assertTrue(http.requests.get(0).uri().toString().startsWith("https://gmail.test/users/me/messages?q=has%3Aattachment"));
        assertEquals("Bearer token-0", http.requests.get(0).headers().get("Authorization"));
        assertFalse(http.requests.get(0).toString().contains("token"));

        GmailClient.Message m = g.getMessage("m1");
        assertEquals("billing@acme.example", m.from());
        assertEquals("Invoice 1001", m.subject());
        assertEquals(Instant.ofEpochMilli(1766140000000L), m.receivedAt());
        assertEquals(2, m.attachments().size());                 // the inline text body is not an attachment
        GmailClient.Attachment a = m.attachments().get(0);
        assertEquals("1", a.partId());
        assertEquals("invoice 1001.pdf", a.filename());
        assertArrayEquals(pdf, g.downloadAttachment("m1", a, 10_000));
        try {
            g.downloadAttachment("m1", a, 100);                   // declared size 1234 > limit
            fail();
        } catch (GoogleApiException e) {
            assertEquals(GoogleApiException.Kind.INVALID_RESPONSE, e.kind());
        }
    }

    @Test
    public void sendBuildsOneMessageWithoutHeaderInjection() throws Exception {
        ScriptedHttp http = ScriptedHttp.of(r -> ScriptedHttp.json(200, "{\"id\":\"sent-1\"}"));
        GmailRestClient g = new GmailRestClient(api(http, new AtomicInteger()), "me", "https://gmail.test/users/");
        assertEquals("sent-1", g.send("ap@corp.example\r\nBcc: evil@x.example", "Alert\nBcc: evil@x.example", "body"));
        String json = http.bodyOf(0);
        String raw = json.substring(json.indexOf(":\"") + 2, json.lastIndexOf('"'));
        String mime = new String(Base64.getUrlDecoder().decode(raw), StandardCharsets.UTF_8);
        assertTrue(mime.startsWith("To: ap@corp.example Bcc: evil@x.example\r\n"));
        assertFalse(mime.contains("\r\nBcc:"));
        assertTrue(http.requests.get(0).uri().toString().endsWith("/me/messages/send"));
    }

    @Test
    public void expiredTokenIsRefreshedOnceThenErrorsAreClassified() throws Exception {
        AtomicInteger inv = new AtomicInteger();
        AtomicInteger n = new AtomicInteger();
        ScriptedHttp http = ScriptedHttp.of(r -> n.incrementAndGet() == 1
                ? ScriptedHttp.json(401, "{}") : ScriptedHttp.json(200, "{\"messages\":[]}"));
        GmailRestClient g = new GmailRestClient(api(http, inv), "me", "https://gmail.test/users/");
        assertEquals(List.of(), g.listMessageIds("q", 5));
        assertEquals(1, inv.get());
        assertEquals("Bearer token-1", http.requests.get(1).headers().get("Authorization"));

        int[] statuses = {401, 403, 404, 429, 500};
        GoogleApiException.Kind[] kinds = {GoogleApiException.Kind.AUTH_REVOKED, GoogleApiException.Kind.PERMISSION_DENIED,
                GoogleApiException.Kind.NOT_FOUND, GoogleApiException.Kind.RATE_LIMITED, GoogleApiException.Kind.SERVER_ERROR};
        for (int i = 0; i < statuses.length; i++) {
            int s = statuses[i];
            GmailRestClient bad = new GmailRestClient(api(ScriptedHttp.of(r -> ScriptedHttp.json(s, "{}")), new AtomicInteger()),
                    "me", "https://gmail.test/users/");
            try {
                bad.listMessageIds("q", 5);
                fail();
            } catch (GoogleApiException e) {
                assertEquals(kinds[i], e.kind());
                assertEquals(s, e.httpStatus());
            }
        }
        GmailRestClient garbage = new GmailRestClient(api(ScriptedHttp.of(r -> ScriptedHttp.json(200, "<html>")),
                new AtomicInteger()), "me", "https://gmail.test/users/");
        try {
            garbage.getMessage("m");
            fail();
        } catch (GoogleApiException e) {
            assertEquals(GoogleApiException.Kind.INVALID_RESPONSE, e.kind());
        }
    }

    @Test
    public void driveListsAllPagesAndDownloads() throws Exception {
        ScriptedHttp http = ScriptedHttp.of(r -> {
            String u = r.uri().toString();
            if (u.contains("alt=media")) {
                return new GoogleHttp.Response(200, "Invoice No: X".getBytes(StandardCharsets.UTF_8));
            }
            if (u.contains("pageToken=p2")) {
                return ScriptedHttp.json(200, "{\"files\":[{\"id\":\"f2\",\"name\":\"b.txt\",\"mimeType\":\"text/plain\","
                        + "\"size\":\"13\",\"modifiedTime\":\"2026-12-18T09:00:00Z\"}]}");
            }
            return ScriptedHttp.json(200, "{\"nextPageToken\":\"p2\",\"files\":[{\"id\":\"f1\",\"name\":\"a.pdf\","
                    + "\"mimeType\":\"application/pdf\",\"size\":\"10\",\"modifiedTime\":\"2026-12-17T09:00:00Z\","
                    + "\"md5Checksum\":\"abc\"}]}");
        });
        DriveRestClient d = new DriveRestClient(api(http, new AtomicInteger()), "https://drive.test/files");
        List<DriveClient.DriveFile> files = d.listFolder("Folder_123-abc");
        assertEquals(2, files.size());
        assertEquals("abc", files.get(0).version());
        assertEquals("2026-12-18T09:00:00Z", files.get(1).version());
        assertTrue(http.requests.get(0).uri().getRawQuery().contains("trashed%20%3D%20false"));
        assertEquals("Invoice No: X", new String(d.download(files.get(1), 100), StandardCharsets.UTF_8));
        try {
            d.listFolder("x' or '1'='1");
            fail();
        } catch (GoogleApiException e) {
            assertEquals(GoogleApiException.Kind.NOT_CONFIGURED, e.kind());
        }
    }

    @Test
    public void imagesInsideTheEmailBodyAreNotAttachments() {
        java.util.Map<String, Object> logo = java.util.Map.of("mimeType", "image/png", "headers", java.util.List.of(
                java.util.Map.of("name", "Content-ID", "value", "<logo@news>")));
        java.util.Map<String, Object> inline = java.util.Map.of("mimeType", "image/jpeg", "headers", java.util.List.of(
                java.util.Map.of("name", "Content-Disposition", "value", "inline; filename=\"x.jpg\"")));
        java.util.Map<String, Object> attached = java.util.Map.of("mimeType", "image/jpeg", "headers", java.util.List.of(
                java.util.Map.of("name", "Content-Disposition", "value", "attachment; filename=\"scan.jpg\"")));
        java.util.Map<String, Object> inlinePdf = java.util.Map.of("mimeType", "application/pdf", "headers", java.util.List.of(
                java.util.Map.of("name", "Content-Disposition", "value", "inline; filename=\"invoice.pdf\"")));
        org.junit.Assert.assertTrue(GmailRestClient.inlineImage(logo));
        org.junit.Assert.assertTrue(GmailRestClient.inlineImage(inline));
        org.junit.Assert.assertFalse(GmailRestClient.inlineImage(attached));
        org.junit.Assert.assertFalse("PDFs are always documents", GmailRestClient.inlineImage(inlinePdf));
    }
}