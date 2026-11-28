package docagent.config;

import org.junit.Test;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Tests environment-based configuration loading, validation, and secret masking.
 */
public class PlatformConfigTest {

    @Test
    public void defaultsProvideValidSettingsWithNoSecrets() {
        PlatformConfig cfg = PlatformConfig.defaults();
        assertEquals(Path.of("samples/inbox"), cfg.pipeline().inboxDir());
        assertEquals(4, cfg.pipeline().workers());
        assertEquals(300_000L, cfg.pipeline().globalBudgetMillis());
        assertEquals(8080, cfg.server().port());
        assertFalse(cfg.gemini().isConfigured());
        assertTrue(cfg.googleWorkspace().credentialsPath().isEmpty());
        assertTrue(cfg.storage().jdbcUrl().isEmpty());
    }

    @Test
    public void loadsOverridesFromEnvSourceAndMasksSecretsInToString() {
        EnvSource env = EnvSource.of(Map.of(
                "DOCAGENT_WORKERS", "6",
                "DOCAGENT_BUDGET_CREDITS", "125.5",
                "DOCAGENT_PORT", "9090",
                "GEMINI_API_KEY", "super-secret-gemini-key",
                "GEMINI_TIMEOUT_MS", "5000",
                "DOCAGENT_DB_URL", "jdbc:postgresql://localhost:5432/docagent",
                "DOCAGENT_DB_USER", "docuser",
                "DOCAGENT_DB_PASSWORD", "super-secret-db-pass"
        ));
        PlatformConfig cfg = PlatformConfig.fromEnvironment(env);

        assertEquals(6, cfg.pipeline().workers());
        assertEquals(125_500L, cfg.pipeline().globalBudgetMillis());
        assertEquals(9090, cfg.server().port());
        assertEquals(0.75, cfg.triggers().lowConfidenceThreshold(), 1e-9);
        assertTrue(cfg.gemini().isConfigured());
        assertEquals("super-secret-gemini-key", cfg.gemini().apiKey().orElseThrow());
        assertEquals(Duration.ofMillis(5000), cfg.gemini().timeout());
        assertEquals("docuser", cfg.storage().username().orElseThrow());

        String printed = cfg.toString();
        assertFalse("Gemini API key leaked in toString", printed.contains("super-secret-gemini-key"));
        assertFalse("DB password leaked in toString", printed.contains("super-secret-db-pass"));
        assertTrue(printed.contains("***"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsInvalidPort() {
        PlatformConfig.fromEnvironment(EnvSource.of(Map.of("DOCAGENT_PORT", "70000")));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsNonNumericWorkerCount() {
        PlatformConfig.fromEnvironment(EnvSource.of(Map.of("DOCAGENT_WORKERS", "many")));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsOutOfRangeLowConfidenceThreshold() {
        PlatformConfig.fromEnvironment(EnvSource.of(Map.of("DOCAGENT_LOW_CONFIDENCE_THRESHOLD", "1.5")));
    }

    @Test
    public void driveFolderAcceptsAnIdOrAPastedLink() {
        String id = "1LvFlYy3-2OSbLYk1s6uV_2uuuY-WUSSt";
        assertEquals(id, PlatformConfig.driveFolderId(id));
        assertEquals(id, PlatformConfig.driveFolderId("https://drive.google.com/drive/folders/" + id + "?usp=drive_link"));
        assertEquals(id, PlatformConfig.driveFolderId(" https://drive.google.com/drive/u/0/folders/" + id + " "));
        assertEquals(java.util.Optional.of(id), PlatformConfig.fromEnvironment(EnvSource.of(Map.of(
                "DOCAGENT_DRIVE_FOLDER_ID", "https://drive.google.com/drive/folders/" + id))).googleWorkspace().driveFolderId());
        for (String bad : new String[]{"https://evil.example/drive/folders/" + id, "../../etc", "a b"}) {
            try {
                PlatformConfig.driveFolderId(bad);
                throw new AssertionError("accepted " + bad);
            } catch (IllegalArgumentException expected) {
                // expected
            }
        }
    }
}