package docagent.config;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Tests .env loading, layering over real environment variables, and the Phase 3 Gemini settings. */
public class DotenvTest {

    @Test
    public void parsesCommentsQuotesExportAndInlineComments() {
        Map<String, String> m = EnvSource.parseDotenv(List.of(
                "# comment", "", "GEMINI_API_KEY=abc123", "export GEMINI_MODEL=\"gemini-2.5-pro\"",
                "DOCAGENT_PORT=9090 # inline", "QUOTED='a # not comment'", "bad line", "=novalue", "BAD-KEY=x"));
        assertEquals("abc123", m.get("GEMINI_API_KEY"));
        assertEquals("gemini-2.5-pro", m.get("GEMINI_MODEL"));
        assertEquals("9090", m.get("DOCAGENT_PORT"));
        assertEquals("a # not comment", m.get("QUOTED"));
        assertEquals(4, m.size());
    }

    @Test
    public void realEnvironmentWinsOverDotenvAndMissingFileIsEmpty() throws Exception {
        Path f = Files.createTempFile("docagent", ".env");
        try {
            Files.writeString(f, "GEMINI_API_KEY=from-file\nDOCAGENT_WORKERS=3\n", StandardCharsets.UTF_8);
            EnvSource env = EnvSource.layered(EnvSource.of(Map.of("DOCAGENT_WORKERS", "6")), EnvSource.dotenv(f));
            PlatformConfig cfg = PlatformConfig.fromEnvironment(env);
            assertEquals(6, cfg.pipeline().workers());
            assertTrue(cfg.gemini().isConfigured());
            assertFalse(cfg.toString().contains("from-file"));
        } finally {
            Files.deleteIfExists(f);
        }
        assertEquals(Optional.empty(), EnvSource.dotenv(Path.of("does-not-exist.env")).get("GEMINI_API_KEY"));
    }

    @Test
    public void geminiSettingsReadCapPricesAndBaseUrl() {
        PlatformConfig cfg = PlatformConfig.fromEnvironment(EnvSource.of(Map.of(
                "GEMINI_MAX_CALLS_PER_RUN", "7", "GEMINI_INPUT_USD_PER_MTOK", "1.25",
                "GEMINI_BASE_URL", "http://localhost:9999")));
        assertEquals(7, cfg.gemini().maxCallsPerRun());
        assertEquals(1.25, cfg.gemini().inputUsdPerMillion(), 1e-9);
        assertEquals("http://localhost:9999", cfg.gemini().baseUrl());
        assertFalse(cfg.gemini().isConfigured());
        // Phase 1 constructor still works
        assertEquals(200, new PlatformConfig.GeminiSettings(Optional.empty(), "m", Duration.ofSeconds(1), 0).maxCallsPerRun());
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsNonHttpBaseUrl() {
        PlatformConfig.fromEnvironment(EnvSource.of(Map.of("GEMINI_BASE_URL", "ftp://x")));
    }
}
