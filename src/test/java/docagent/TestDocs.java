package docagent;

import docagent.dsl.ParseOutcome;
import docagent.dsl.PolicyParser;
import docagent.dsl.ast.Policy;
import docagent.extract.ToolRegistry;
import docagent.ingest.DocumentLoader;
import docagent.model.DocumentRecord;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Shared test fixtures. Tests run with the project root as working directory. */
public final class TestDocs {

    private TestDocs() {
    }

    /** Folder with the sample documents as text. */
    public static final Path SOURCES = Path.of("samples", "source");

    /**
     * @param pages page texts
     * @return a document called "t" with those pages
     */
    public static DocumentRecord doc(String... pages) {
        return new DocumentRecord("t", "test", Arrays.asList(pages), Instant.EPOCH);
    }

    /**
     * @param name file name in samples/source, e.g. "invoice_acme_1001.txt"
     * @return the loaded sample
     */
    public static DocumentRecord sample(String name) {
        try {
            return new DocumentLoader().load(SOURCES.resolve(name));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** @return the invoice and contract policies from policies/, which must parse without errors */
    public static List<Policy> realPolicies() {
        PolicyParser parser = new PolicyParser(ToolRegistry.standard().names());
        List<Policy> all = new ArrayList<>();
        for (String f : List.of("invoice.policy", "contract.policy")) {
            try {
                ParseOutcome o = parser.parseFile(Path.of("policies", f));
                if (o.hasErrors()) {
                    throw new AssertionError(f + " has errors: " + o.diagnostics());
                }
                all.addAll(o.policies());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return all;
    }
}
