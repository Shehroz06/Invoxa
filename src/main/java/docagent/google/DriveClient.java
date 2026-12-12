package docagent.google;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The Google Drive operations the platform needs. Implementations: {@link DriveRestClient} and test
 * fakes.
 */
public interface DriveClient {

    /**
     * A file in the watched folder.
     *
     * @param id           Drive file id
     * @param name         file name (untrusted)
     * @param mimeType     MIME type
     * @param size         size in bytes (0 if unknown)
     * @param modifiedTime last modification
     * @param md5          content checksum if Drive provides one
     */
    record DriveFile(String id, String name, String mimeType, long size, Instant modifiedTime, Optional<String> md5) {
        /** Validates. */
        public DriveFile {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(mimeType, "mimeType");
            Objects.requireNonNull(modifiedTime, "modifiedTime");
            Objects.requireNonNull(md5, "md5");
        }

        /** @return identifies this content version: the checksum, else the modification time */
        public String version() {
            return md5.orElse(modifiedTime.toString());
        }
    }

    /**
     * @param folderId the folder; not blank
     * @return the non-trashed files directly in it, oldest change first
     */
    List<DriveFile> listFolder(String folderId) throws GoogleApiException;

    /**
     * @param maxBytes refuse larger files
     * @return the file content
     */
    byte[] download(DriveFile file, long maxBytes) throws GoogleApiException;
}
