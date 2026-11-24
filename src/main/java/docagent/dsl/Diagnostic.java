package docagent.dsl;

import java.util.Objects;

/**
 * A problem found while reading a policy file.
 *
 * @param source   the file (or source name) it was found in; not null
 * @param severity how serious it is; not null
 * @param line     1-based line, or 0 if unknown
 * @param column   1-based column, or 0 if unknown
 * @param message  description; not null
 */
public record Diagnostic(String source, Severity severity, int line, int column, String message) {

    /** How serious a diagnostic is. */
    public enum Severity {
        /** The affected rule, field or policy was left out. */
        ERROR,
        /** Suspicious but harmless; nothing was left out. */
        WARNING
    }

    /** Checks the reference components are present. */
    public Diagnostic {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(message, "message");
    }

    @Override
    public String toString() {
        return source + ":" + line + ":" + column + ": " + severity.name().toLowerCase() + ": " + message;
    }
}
