package docagent.config;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Abstraction over environment variable lookup so configuration loading can be tested
 * deterministically without mutating process environment variables.
 */
@FunctionalInterface
public interface EnvSource {

    /**
     * Looks up an environment variable by name.
     *
     * @param name variable name; non-blank
     * @return the value if present and non-blank, otherwise empty
     */
    Optional<String> get(String name);

    /**
     * @return an {@link EnvSource} backed by {@link System#getenv(String)}
     */
    static EnvSource system() {
        return name -> {
            Objects.requireNonNull(name, "name");
            String value = System.getenv(name);
            return (value == null || value.isBlank()) ? Optional.empty() : Optional.of(value.strip());
        };
    }

    /**
     * @param values map of variable names to values; defensively copied
     * @return an in-memory {@link EnvSource} for tests
     */
    static EnvSource of(Map<String, String> values) {
        Objects.requireNonNull(values, "values");
        Map<String, String> copy = Collections.unmodifiableMap(new HashMap<>(values));
        return name -> {
            Objects.requireNonNull(name, "name");
            String value = copy.get(name);
            return (value == null || value.isBlank()) ? Optional.empty() : Optional.of(value.strip());
        };
    }

    /**
     * @param primary  consulted first; not null
     * @param fallback consulted when primary has no value; not null
     * @return a source that prefers primary
     */
    static EnvSource layered(EnvSource primary, EnvSource fallback) {
        Objects.requireNonNull(primary, "primary");
        Objects.requireNonNull(fallback, "fallback");
        return name -> {
            Optional<String> v = primary.get(name);
            return v.isPresent() ? v : fallback.get(name);
        };
    }

    /**
     * Reads a {@code .env} file: {@code KEY=VALUE} lines, {@code #} comments, blank lines, an
     * optional {@code export } prefix, and values optionally wrapped in single or double quotes.
     * A missing file yields an empty source, so the platform still runs from real environment
     * variables or defaults.
     *
     * @param file path of the .env file; not null
     * @return an in-memory source with the file's entries
     * @throws UncheckedIOException if the file exists but cannot be read
     */
    static EnvSource dotenv(Path file) {
        Objects.requireNonNull(file, "file");
        if (!Files.isRegularFile(file)) {
            return of(Map.of());
        }
        try {
            return of(parseDotenv(Files.readAllLines(file, StandardCharsets.UTF_8)));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + file, e);
        }
    }

    /**
     * @param lines lines of a .env file
     * @return the KEY=VALUE pairs; later duplicates win; malformed lines are skipped
     */
    static Map<String, String> parseDotenv(List<String> lines) {
        Map<String, String> out = new HashMap<>();
        for (String raw : lines) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (line.startsWith("export ")) {
                line = line.substring(7).strip();
            }
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = line.substring(0, eq).strip();
            String value = line.substring(eq + 1).strip();
            if (value.length() >= 2 && (value.startsWith("\"") && value.endsWith("\"")
                    || value.startsWith("'") && value.endsWith("'"))) {
                value = value.substring(1, value.length() - 1);
            } else {
                int hash = value.indexOf(" #");
                if (hash >= 0) {
                    value = value.substring(0, hash).strip();
                }
            }
            if (!key.isEmpty() && key.chars().allMatch(c -> Character.isLetterOrDigit(c) || c == '_')) {
                out.put(key, value);
            }
        }
        return out;
    }
}
