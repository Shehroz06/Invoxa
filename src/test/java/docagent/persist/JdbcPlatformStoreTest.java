package docagent.persist;

import docagent.config.PlatformConfig;
import org.junit.After;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;

import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Runs the store contract against PostgreSQL. Skipped unless DOCAGENT_DB_URL is configured
 * (environment or .env). Each test uses its own throw-away schema, so real data is never touched.
 */
public class JdbcPlatformStoreTest extends PlatformStoreContract {

    private static PlatformConfig.StorageSettings settings;
    private Database admin;
    private String schema;

    @BeforeClass
    public static void needsDatabase() {
        settings = PlatformConfig.fromEnvironment().storage();
        Assume.assumeTrue("DOCAGENT_DB_URL not set - PostgreSQL tests skipped", settings.enabled());
    }

    private Database base() {
        return new Database(settings.jdbcUrl().get(), settings.username().orElse(""), settings.password().orElse(""));
    }

    @Override
    protected PlatformStore store() {
        schema = "docagent_test_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        admin = base();
        exec(admin, "CREATE SCHEMA " + schema);
        String url = settings.jdbcUrl().get();
        Database db = new Database(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
                settings.username().orElse(""), settings.password().orElse(""));
        List<Integer> applied = new Migrator(db, java.nio.file.Path.of("db/migrations")).migrate();
        assertTrue(applied.contains(1));
        assertTrue("second run applies nothing", new Migrator(db, java.nio.file.Path.of("db/migrations")).migrate().isEmpty());
        return new JdbcPlatformStore(db);
    }

    @After
    public void dropSchema() {
        if (schema != null) {
            exec(admin, "DROP SCHEMA " + schema + " CASCADE");
        }
    }

    private static void exec(Database db, String sql) {
        try (Connection c = db.connect(); Statement s = c.createStatement()) {
            s.execute(sql);
        } catch (java.sql.SQLException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void wrongPasswordIsAReportedConnectionFailureWithoutTheSecret() {
        Database bad = new Database(settings.jdbcUrl().get(), settings.username().orElse("x"), "definitely-wrong-pw");
        try {
            bad.connect().close();
            throw new AssertionError("login with a wrong password succeeded");
        } catch (StoreException e) {
            assertTrue(!e.getMessage().contains("definitely-wrong-pw"));
        } catch (java.sql.SQLException e) {
            throw new AssertionError(e);
        }
        assertEquals(-1, bad.toString().indexOf("definitely-wrong-pw"));
    }
}
