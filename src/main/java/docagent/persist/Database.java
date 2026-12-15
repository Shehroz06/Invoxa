package docagent.persist;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Properties;

/**
 * Opens JDBC connections to PostgreSQL. One short-lived connection per unit of work keeps the code
 * simple and safe under concurrency (the agent writes through one background thread; the dashboard
 * API reads on its own threads). {@code toString()} never shows the password.
 */
public final class Database {

    private final String url;
    private final String user;
    private final String password;

    /**
     * @param url      JDBC URL, e.g. jdbc:postgresql://localhost:54328/invoxa
     * @param user     database user; not blank
     * @param password database password; not null
     */
    public Database(String url, String user, String password) {
        if (url == null || !url.startsWith("jdbc:postgresql:")) {
            throw new IllegalArgumentException("DOCAGENT_DB_URL must start with jdbc:postgresql:");
        }
        if (user == null || user.isBlank()) {
            throw new IllegalArgumentException("DOCAGENT_DB_USER must not be blank");
        }
        this.url = url;
        this.user = user;
        this.password = Objects.requireNonNull(password, "password");
    }

    /**
     * @return a new connection with auto-commit on; the caller closes it
     * @throws StoreException (transient) if the database cannot be reached or rejects the login
     */
    public Connection connect() {
        Properties p = new Properties();
        p.setProperty("user", user);
        p.setProperty("password", password);
        p.setProperty("connectTimeout", "5");
        p.setProperty("socketTimeout", "30");
        p.setProperty("ApplicationName", "docagent");
        try {
            return DriverManager.getConnection(url, p);
        } catch (SQLException e) {
            throw new StoreException("cannot connect to " + url + " as " + user + ": " + firstLine(e.getMessage()),
                    isConnectionProblem(e), e);
        }
    }

    /** @return true for SQLSTATE class 08 (connection exception) and similar */
    static boolean isConnectionProblem(SQLException e) {
        String state = e.getSQLState();
        return state == null || state.startsWith("08") || state.startsWith("57P");
    }

    static String firstLine(String s) {
        if (s == null) {
            return "";
        }
        int nl = s.indexOf('\n');
        return nl < 0 ? s : s.substring(0, nl);
    }

    @Override
    public String toString() {
        return "Database[" + url + ", user=" + user + ", password=***]";
    }
}
