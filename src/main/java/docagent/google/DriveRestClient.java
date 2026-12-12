package docagent.google;

import docagent.ai.Json;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * {@link DriveClient} over the Drive REST API v3 (files.list and files.get?alt=media). Read-only.
 */
public final class DriveRestClient implements DriveClient {

    /** Default API root. */
    public static final String DEFAULT_BASE = "https://www.googleapis.com/drive/v3/files";
    /** Safety bound on pages per listing. */
    static final int MAX_PAGES = 20;

    private final GoogleApi api;
    private final String base;

    /**
     * @param api  authorized API helper; not null
     * @param base API root; not null
     */
    public DriveRestClient(GoogleApi api, String base) {
        this.api = Objects.requireNonNull(api, "api");
        this.base = Objects.requireNonNull(base, "base");
    }

    /** Uses the real API root. */
    public DriveRestClient(GoogleApi api) {
        this(api, DEFAULT_BASE);
    }

    @Override
    public List<DriveFile> listFolder(String folderId) throws GoogleApiException {
        if (folderId == null || !folderId.matches("[A-Za-z0-9_-]{5,200}")) {
            throw new GoogleApiException(GoogleApiException.Kind.NOT_CONFIGURED,
                    "DOCAGENT_DRIVE_FOLDER_ID is not a valid Drive folder id", 0);
        }
        String q = "'" + folderId + "' in parents and trashed = false";
        List<DriveFile> files = new ArrayList<>();
        String pageToken = null;
        for (int page = 0; page < MAX_PAGES; page++) {
            String uri = base + "?q=" + GoogleApi.enc(q)
                    + "&fields=" + GoogleApi.enc("nextPageToken,files(id,name,mimeType,size,modifiedTime,md5Checksum)")
                    + "&orderBy=modifiedTime&pageSize=100&supportsAllDrives=true&includeItemsFromAllDrives=true"
                    + (pageToken == null ? "" : "&pageToken=" + GoogleApi.enc(pageToken));
            Map<String, Object> r = api.getJson(uri, "list Drive folder");
            for (Object f : Json.asArray(r.get("files")).orElse(List.of())) {
                Map<String, Object> m = Json.asObject(f).orElse(Map.of());
                Optional<String> id = Json.asString(m.get("id"));
                if (id.isEmpty()) {
                    continue;
                }
                files.add(new DriveFile(id.get(), Json.asString(m.get("name")).orElse(""),
                        Json.asString(m.get("mimeType")).orElse(""),
                        Json.asString(m.get("size")).map(Long::parseLong).orElse(0L),
                        Json.asString(m.get("modifiedTime")).map(Instant::parse).orElse(Instant.EPOCH),
                        Json.asString(m.get("md5Checksum"))));
            }
            pageToken = Json.asString(r.get("nextPageToken")).orElse(null);
            if (pageToken == null) {
                break;
            }
        }
        return List.copyOf(files);
    }

    @Override
    public byte[] download(DriveFile file, long maxBytes) throws GoogleApiException {
        if (file.size() > maxBytes) {
            throw new GoogleApiException(GoogleApiException.Kind.INVALID_RESPONSE,
                    "Drive file " + file.name() + " is " + file.size() + " bytes (limit " + maxBytes + ")", 0);
        }
        return api.getBytes(base + "/" + GoogleApi.enc(file.id()) + "?alt=media&supportsAllDrives=true", maxBytes,
                "download Drive file");
    }
}
