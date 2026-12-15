package docagent.persist;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Applies versioned SQL migrations ({@code V<n>__<name>.sql}) in order. Each migration runs in its
 * own transaction together with its row in {@code schema_version}, so a failed migration leaves no
 * half-built schema, and running the migrator again applies only what is missing.
 */
public final class Migrator {

    private static final Pattern NAME = Pattern.compile("V(\\d+)__([A-Za-z0-9_]+)\\.sql");

    /** One migration file. */
    record Migration(int version, String name, Path file) {
    }

    private final Database db;
    private final Path dir;

    /**
     * @param db  database; not null
     * @param dir directory with migration files; not null
     */
    public Migrator(Database db, Path dir) {
        this.db = Objects.requireNonNull(db, "db");
        this.dir = Objects.requireNonNull(dir, "dir");
    }

    /**
     * @return the versions applied by this call (empty if the schema was current)
     * @throws StoreException if a migration fails (it is rolled back)
     */
    public List<Integer> migrate() {
        List<Migration> all = scan(dir);
        List<Integer> applied = new ArrayList<>();
        try (Connection c = db.connect()) {
            try (Statement s = c.createStatement()) {
                s.execute("CREATE TABLE IF NOT EXISTS schema_version (version INTEGER PRIMARY KEY, "
                        + "name VARCHAR(200) NOT NULL, applied_at TIMESTAMPTZ NOT NULL DEFAULT now())");
            }
            for (Migration m : all) {
                if (isApplied(c, m.version())) {
                    continue;
                }
                c.setAutoCommit(false);
                try (Statement s = c.createStatement()) {
                    // serialize concurrent migrators (two servers starting at once)
                    s.execute("LOCK TABLE schema_version IN EXCLUSIVE MODE");
                    if (isApplied(c, m.version())) {
                        c.rollback();
                        continue;
                    }
                    for (String sql : statements(Files.readString(m.file(), StandardCharsets.UTF_8))) {
                        s.execute(sql);
                    }
                    try (PreparedStatement p = c.prepareStatement("INSERT INTO schema_version (version, name) VALUES (?, ?)")) {
                        p.setInt(1, m.version());
                        p.setString(2, m.name());
                        p.executeUpdate();
                    }
                    c.commit();
                    applied.add(m.version());
                } catch (SQLException | IOException e) {
                    c.rollback();
                    throw new StoreException("migration V" + m.version() + " " + m.name() + " failed: "
                            + Database.firstLine(e.getMessage()), false, e);
                } finally {
                    c.setAutoCommit(true);
                }
            }
        } catch (SQLException e) {
            throw new StoreException("migration failed: " + Database.firstLine(e.getMessage()),
                    Database.isConnectionProblem(e), e);
        }
        return applied;
    }

    private static boolean isApplied(Connection c, int version) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("SELECT 1 FROM schema_version WHERE version = ?")) {
            p.setInt(1, version);
            try (ResultSet r = p.executeQuery()) {
                return r.next();
            }
        }
    }

    /** @return migrations in the directory, by version; duplicate versions are rejected */
    static List<Migration> scan(Path dir) {
        List<Migration> list = new ArrayList<>();
        try (Stream<Path> s = Files.list(dir)) {
            for (Path p : s.sorted().toList()) {
                Matcher m = NAME.matcher(p.getFileName().toString());
                if (m.matches()) {
                    list.add(new Migration(Integer.parseInt(m.group(1)), m.group(2), p));
                }
            }
        } catch (IOException e) {
            throw new StoreException("cannot read migrations from " + dir.toAbsolutePath(), false, e);
        }
        list.sort(java.util.Comparator.comparingInt(Migration::version));
        for (int i = 1; i < list.size(); i++) {
            if (list.get(i).version() == list.get(i - 1).version()) {
                throw new StoreException("duplicate migration version V" + list.get(i).version(), false, null);
            }
        }
        return list;
    }

    /**
     * Splits a script into statements at semicolons that end a line, ignoring "--" comment lines.
     * (The schema uses no functions or quoted semicolons.)
     */
    static List<String> statements(String script) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String line : script.split("\\R")) {
            String t = line.strip();
            if (t.isEmpty() || t.startsWith("--")) {
                continue;
            }
            cur.append(line).append('\n');
            if (t.endsWith(";")) {
                String sql = cur.toString().strip();
                out.add(sql.substring(0, sql.length() - 1));
                cur.setLength(0);
            }
        }
        if (!cur.toString().isBlank()) {
            out.add(cur.toString().strip());
        }
        return out;
    }
}
