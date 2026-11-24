package docagent.dsl;

import docagent.dsl.ast.Policy;
import docagent.dsl.gen.DocPolicyLexer;
import docagent.dsl.gen.DocPolicyParser;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Front end of the DSL: source text to checked AST.
 * <ol>
 *   <li>ANTLR lexer and parser (generated from grammar/DocPolicy.g4) build a parse tree,
 *       reporting syntax errors to a {@link SyntaxErrorCollector} and recovering.</li>
 *   <li>{@link AstBuilder} (an ANTLR visitor) turns the parse tree into the immutable AST,
 *       leaving out elements the syntax errors damaged.</li>
 *   <li>{@link PolicyValidator} checks names, functions and tools.</li>
 * </ol>
 *
 * <p>Thread safety: immutable (one final Set); each call builds its own lexer and parser.
 */
public final class PolicyParser {

    private final Set<String> knownTools;

    /**
     * @param knownTools names of the extraction tools rules may refer to; not null
     */
    public PolicyParser(Set<String> knownTools) {
        this.knownTools = Set.copyOf(knownTools);
    }

    /**
     * Parses and checks policy source. Never throws on malformed input.
     *
     * @param text       the source text; not null
     * @param sourceName a name for the source, used in diagnostics; not null
     * @return the valid policies and every diagnostic, sorted by line then column
     */
    public ParseOutcome parse(String text, String sourceName) {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(sourceName, "sourceName");
        List<Diagnostic> diagnostics = new ArrayList<>();
        SyntaxErrorCollector errors = new SyntaxErrorCollector(sourceName, diagnostics);

        DocPolicyLexer lexer = new DocPolicyLexer(CharStreams.fromString(text, sourceName));
        lexer.removeErrorListeners();
        lexer.addErrorListener(errors);
        DocPolicyParser parser = new DocPolicyParser(new CommonTokenStream(lexer));
        parser.removeErrorListeners();
        parser.addErrorListener(errors);

        DocPolicyParser.ProgramContext tree = parser.program();
        AstBuilder builder = new AstBuilder(sourceName, diagnostics);
        List<Policy> built = builder.build(tree);
        List<Policy> valid = new PolicyValidator(knownTools).validate(built, builder.lines(), sourceName, diagnostics);

        diagnostics.sort(Comparator.comparingInt(Diagnostic::line).thenComparingInt(Diagnostic::column));
        return new ParseOutcome(valid, diagnostics);
    }

    /**
     * @param file a policy file (UTF-8); not null
     * @return as {@link #parse(String, String)}, with the file name as source name
     * @throws IOException if the file cannot be read
     */
    public ParseOutcome parseFile(Path file) throws IOException {
        return parse(Files.readString(file, StandardCharsets.UTF_8), file.getFileName().toString());
    }
}
