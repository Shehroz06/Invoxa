package docagent.dsl;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;

import java.util.List;

/**
 * ANTLR error listener that records lexer and parser errors as diagnostics instead of printing
 * them to stderr. ANTLR's default error strategy keeps parsing after each error (it inserts or
 * deletes a token, or resynchronises at the next ';' or '}'), so one typo does not stop the
 * rest of the file from being read.
 */
final class SyntaxErrorCollector extends BaseErrorListener {

    private final String source;
    private final List<Diagnostic> diagnostics;

    SyntaxErrorCollector(String source, List<Diagnostic> diagnostics) {
        this.source = source;
        this.diagnostics = diagnostics;
    }

    @Override
    public void syntaxError(Recognizer<?, ?> recognizer, Object offendingSymbol, int line, int charPositionInLine,
                            String msg, RecognitionException e) {
        diagnostics.add(new Diagnostic(source, Diagnostic.Severity.ERROR, line, charPositionInLine + 1, "syntax: " + msg));
    }
}
