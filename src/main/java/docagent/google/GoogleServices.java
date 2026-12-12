package docagent.google;

import docagent.config.PlatformConfig.GoogleWorkspaceSettings;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * Builds the Google clients from {@link GoogleWorkspaceSettings}. Construction fails with a clear
 * NOT_CONFIGURED / NOT_AUTHORIZED error (never a stack trace) when the client secret or token is
 * missing, so {@code serve} can explain what to do and keep running without Google features.
 */
public final class GoogleServices {

    /** Per-request timeout for Google APIs. */
    public static final Duration TIMEOUT = Duration.ofSeconds(30);

    private final GoogleWorkspaceSettings settings;
    private final OAuthClientConfig client;
    private final TokenStore tokens;
    private final GoogleHttp http;
    private final AccessTokenProvider provider;

    private GoogleServices(GoogleWorkspaceSettings settings, OAuthClientConfig client, TokenStore tokens,
                           GoogleHttp http, Clock clock) {
        this.settings = settings;
        this.client = client;
        this.tokens = tokens;
        this.http = http;
        this.provider = new RefreshingTokenProvider(client, tokens, http, clock, TIMEOUT);
    }

    /**
     * @param settings Google settings; not null
     * @param http     transport; not null
     * @param clock    clock; not null
     * @return the services (authorization is checked lazily, on the first API call)
     * @throws GoogleApiException NOT_CONFIGURED if GOOGLE_CREDENTIALS_PATH is unset or unreadable
     */
    public static GoogleServices create(GoogleWorkspaceSettings settings, GoogleHttp http, Clock clock)
            throws GoogleApiException {
        Objects.requireNonNull(settings, "settings");
        OAuthClientConfig client = OAuthClientConfig.load(settings.credentialsPath().orElseThrow(() ->
                new GoogleApiException(GoogleApiException.Kind.NOT_CONFIGURED,
                        "GOOGLE_CREDENTIALS_PATH is not set in .env (see docs/google.md)", 0)));
        return new GoogleServices(settings, client, new TokenStore(settings.tokensDirOrDefault()), http, clock);
    }

    /** @return scopes the enabled features need */
    public List<String> requiredScopes() {
        return GoogleScopes.forFeatures(settings.gmailEnabled(), settings.driveEnabled(), settings.notifyEnabled());
    }

    /**
     * Checks that a grant is stored and covers every required scope.
     *
     * @throws GoogleApiException NOT_AUTHORIZED if not, with the fix in the message
     */
    public void requireAuthorization() throws GoogleApiException {
        TokenStore.StoredToken t = tokens.load().orElseThrow(() -> new GoogleApiException(
                GoogleApiException.Kind.NOT_AUTHORIZED, "not signed in to Google; run: .\\dev.ps1 google-auth", 0));
        List<String> missing = requiredScopes().stream().filter(s -> !t.scopes().contains(s)).toList();
        if (!missing.isEmpty()) {
            throw new GoogleApiException(GoogleApiException.Kind.NOT_AUTHORIZED,
                    "stored Google sign-in lacks " + missing + "; run: .\\dev.ps1 google-auth", 0);
        }
    }

    /** @return the authorizer for the one-time consent flow */
    public GoogleAuthorizer authorizer(Clock clock) {
        return new GoogleAuthorizer(client, tokens, http, clock);
    }

    /** @return the token store */
    public TokenStore tokenStore() {
        return tokens;
    }

    /** @return a Gmail client for the configured mailbox */
    public GmailClient gmail() {
        return new GmailRestClient(new GoogleApi(provider, http, TIMEOUT), settings.mailbox());
    }

    /** @return a Drive client */
    public DriveClient drive() {
        return new DriveRestClient(new GoogleApi(provider, http, TIMEOUT));
    }
}
