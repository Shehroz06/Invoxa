package docagent.google;

import docagent.ai.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;

/**
 * OAuth "Desktop app" client from the client secret JSON downloaded from Google Cloud Console
 * (Credentials, OAuth client ID, Desktop app). The file lives outside the source tree and is never
 * committed. {@code toString()} hides the secret.
 *
 * @param clientId     client id; non-blank
 * @param clientSecret client secret; non-blank
 * @param authUri      authorization endpoint
 * @param tokenUri     token endpoint
 */
public record OAuthClientConfig(String clientId, String clientSecret, String authUri, String tokenUri) {

    /** Google's default endpoints. */
    public static final String DEFAULT_AUTH_URI = "https://accounts.google.com/o/oauth2/v2/auth";
    /** Google's default token endpoint. */
    public static final String DEFAULT_TOKEN_URI = "https://oauth2.googleapis.com/token";

    /** Validates fields. */
    public OAuthClientConfig {
        for (String s : new String[]{clientId, clientSecret, authUri, tokenUri}) {
            if (s == null || s.isBlank()) {
                throw new IllegalArgumentException("OAuth client config has a blank field");
            }
        }
    }

    /**
     * @param file client secret JSON ({"installed": {...}} or {"web": {...}})
     * @return the parsed config
     * @throws GoogleApiException NOT_CONFIGURED if the file is missing or not a client secret
     */
    public static OAuthClientConfig load(Path file) throws GoogleApiException {
        Objects.requireNonNull(file, "file");
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new GoogleApiException(GoogleApiException.Kind.NOT_CONFIGURED,
                    "cannot read GOOGLE_CREDENTIALS_PATH file " + file.toAbsolutePath(), 0);
        }
        return parse(text);
    }

    /**
     * @param json client secret JSON text
     * @return the parsed config
     * @throws GoogleApiException NOT_CONFIGURED if it is not a valid client secret
     */
    public static OAuthClientConfig parse(String json) throws GoogleApiException {
        try {
            Map<String, Object> root = Json.asObject(Json.parse(json)).orElseThrow();
            Map<String, Object> c = Json.asObject(root.containsKey("installed") ? root.get("installed") : root.get("web"))
                    .orElseThrow();
            return new OAuthClientConfig(
                    Json.asString(c.get("client_id")).orElseThrow(),
                    Json.asString(c.get("client_secret")).orElseThrow(),
                    Json.asString(c.get("auth_uri")).orElse(DEFAULT_AUTH_URI),
                    Json.asString(c.get("token_uri")).orElse(DEFAULT_TOKEN_URI));
        } catch (RuntimeException e) {
            throw new GoogleApiException(GoogleApiException.Kind.NOT_CONFIGURED,
                    "client secret JSON must contain installed.client_id and installed.client_secret", 0);
        }
    }

    @Override
    public String toString() {
        return "OAuthClientConfig[clientId=" + clientId + ", clientSecret=***]";
    }
}
