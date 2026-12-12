package docagent.google;

import docagent.ai.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Stores the long-lived OAuth refresh token in {@code <tokensDir>/google-token.json}, outside the
 * source tree (default {@code data/google}, which is git-ignored). Writes are atomic, and on POSIX
 * systems the file is readable by the owner only.
 *
 * <p>Thread safety: all methods are synchronized on the instance.
 */
public final class TokenStore {

    /** File name inside the tokens directory. */
    public static final String FILE_NAME = "google-token.json";

    /**
     * A stored grant.
     *
     * @param refreshToken refresh token; non-blank
     * @param scopes       granted scopes
     * @param createdAt    when the user authorized
     */
    public record StoredToken(String refreshToken, List<String> scopes, Instant createdAt) {
        /** Validates and copies. */
        public StoredToken {
            if (refreshToken == null || refreshToken.isBlank()) {
                throw new IllegalArgumentException("refreshToken must not be blank");
            }
            scopes = List.copyOf(scopes);
            Objects.requireNonNull(createdAt, "createdAt");
        }

        @Override
        public String toString() {
            return "StoredToken[refreshToken=***, scopes=" + scopes + ", createdAt=" + createdAt + "]";
        }
    }

    private final Path file;

    /** @param tokensDir directory for the token file; not null */
    public TokenStore(Path tokensDir) {
        this.file = Objects.requireNonNull(tokensDir, "tokensDir").resolve(FILE_NAME);
    }

    /** @return the token file path */
    public Path file() {
        return file;
    }

    /**
     * @return the stored grant, or empty if none
     * @throws GoogleApiException NOT_CONFIGURED if the file exists but is unreadable or corrupt
     */
    public synchronized Optional<StoredToken> load() throws GoogleApiException {
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            Map<String, Object> m = Json.asObject(Json.parse(Files.readString(file, StandardCharsets.UTF_8))).orElseThrow();
            List<String> scopes = Json.asArray(m.get("scopes")).orElse(List.of()).stream()
                    .map(s -> Json.asString(s).orElse("")).filter(s -> !s.isBlank()).toList();
            return Optional.of(new StoredToken(Json.asString(m.get("refresh_token")).orElseThrow(), scopes,
                    Instant.parse(Json.asString(m.get("created_at")).orElse(Instant.EPOCH.toString()))));
        } catch (IOException | RuntimeException e) {
            throw new GoogleApiException(GoogleApiException.Kind.NOT_CONFIGURED,
                    "token file " + file + " is unreadable; delete it and run google-auth again", 0);
        }
    }

    /**
     * Atomically replaces the stored grant.
     *
     * @param token the grant; not null
     * @throws IOException if it cannot be written
     */
    public synchronized void save(StoredToken token) throws IOException {
        Objects.requireNonNull(token, "token");
        Files.createDirectories(file.getParent());
        String json = "{\n  \"refresh_token\": " + Json.quote(token.refreshToken())
                + ",\n  \"scopes\": [" + String.join(", ", token.scopes().stream().map(Json::quote).toList())
                + "],\n  \"created_at\": " + Json.quote(token.createdAt().toString()) + "\n}\n";
        Path tmp = file.resolveSibling(FILE_NAME + ".tmp");
        Files.writeString(tmp, json, StandardCharsets.UTF_8);
        restrict(tmp);
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * Deletes the stored grant (e.g. after it was revoked).
     *
     * @throws IOException if deletion fails
     */
    public synchronized void clear() throws IOException {
        Files.deleteIfExists(file);
    }

    private static void restrict(Path p) {
        try {
            Files.setPosixFilePermissions(p, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException ignored) {
            // Windows: the file sits in the user's own project folder; NTFS ACLs are inherited.
        }
    }
}
