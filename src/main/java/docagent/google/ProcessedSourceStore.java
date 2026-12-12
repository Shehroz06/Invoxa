package docagent.google;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Remembers which external items (Gmail attachments, Drive file versions) were already ingested, so
 * nothing is processed twice, including after a restart. Backed by an append-only tab-separated file
 * ({@code key \t metadata}); a {@code null} path keeps it in memory only (tests).
 *
 * <p>Abstraction function: AF(entries) = the set of ingested item keys, each with its source
 * metadata (email id, sender, file name, ...).
 * <p>Rep invariant: keys are non-blank and contain no tab or line break; values contain no line break.
 * <p>Thread safety: a {@link ReentrantLock} makes "check and mark" atomic ({@link #markIfNew}), so two
 * polls racing on the same item cannot both ingest it.
 */
public final class ProcessedSourceStore {

    private final Optional<Path> file;
    private final Map<String, String> entries = new HashMap<>();
    private final ReentrantLock lock = new ReentrantLock();

    private ProcessedSourceStore(Optional<Path> file) {
        this.file = file;
    }

    /** @return a store that forgets everything on restart (tests) */
    public static ProcessedSourceStore inMemory() {
        return new ProcessedSourceStore(Optional.empty());
    }

    /**
     * @param file the backing file; created on first write
     * @return a store loaded from the file
     * @throws IOException if the file exists but cannot be read
     */
    public static ProcessedSourceStore open(Path file) throws IOException {
        ProcessedSourceStore s = new ProcessedSourceStore(Optional.of(file));
        if (Files.exists(file)) {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (String line : lines) {
                int tab = line.indexOf('\t');
                String key = tab < 0 ? line : line.substring(0, tab);
                if (!key.isBlank()) {
                    s.entries.put(key, tab < 0 ? "" : line.substring(tab + 1));
                }
            }
        }
        assert s.checkRep();
        return s;
    }

    /** @return true if {@code key} was already ingested */
    public boolean contains(String key) {
        lock.lock();
        try {
            return entries.containsKey(key);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically marks {@code key} as ingested if it is new, and persists it.
     *
     * @param key      item key; non-blank, no tab or line break
     * @param metadata free text describing the source; line breaks are replaced
     * @return true if it was new (the caller should ingest it), false if already known
     * @throws IOException if persisting fails (the key is then not marked)
     */
    public boolean markIfNew(String key, String metadata) throws IOException {
        Objects.requireNonNull(key, "key");
        if (key.isBlank() || key.matches(".*[\\t\\r\\n].*")) {
            throw new IllegalArgumentException("invalid key");
        }
        String value = metadata.replaceAll("[\\t\\r\\n]+", " ");
        lock.lock();
        try {
            if (entries.containsKey(key)) {
                return false;
            }
            if (file.isPresent()) {
                Path f = file.get();
                if (f.getParent() != null) {
                    Files.createDirectories(f.getParent());
                }
                try (BufferedWriter w = Files.newBufferedWriter(f, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                    w.write(key + "\t" + value);
                    w.newLine();
                }
            }
            entries.put(key, value);
            assert checkRep();
            return true;
        } finally {
            lock.unlock();
        }
    }

    /** @return number of remembered items */
    public int size() {
        lock.lock();
        try {
            return entries.size();
        } finally {
            lock.unlock();
        }
    }

    /** @return the stored metadata for a key */
    public Optional<String> metadata(String key) {
        lock.lock();
        try {
            return Optional.ofNullable(entries.get(key));
        } finally {
            lock.unlock();
        }
    }

    private boolean checkRep() {
        for (Map.Entry<String, String> e : entries.entrySet()) {
            if (e.getKey().isBlank() || e.getKey().matches(".*[\\t\\r\\n].*") || e.getValue().matches("(?s).*[\\r\\n].*")) {
                throw new AssertionError("invalid entry in ProcessedSourceStore");
            }
        }
        return true;
    }
}
