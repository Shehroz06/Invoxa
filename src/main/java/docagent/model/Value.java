package docagent.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;

/**
 * An immutable typed value. A value is exactly one of: a decimal number, a piece of text,
 * a calendar date, a boolean, or the special MISSING value that stands for
 * "this field could not be found in the document".
 *
 * <p>Values are produced by the extraction tools (from document text) and by the
 * policy interpreter (when it evaluates DSL expressions).
 */
public final class Value {

    /** The kind of a {@link Value}. */
    public enum Kind {
        /** A decimal number. */
        NUMBER,
        /** A piece of text. */
        TEXT,
        /** A calendar date. */
        DATE,
        /** True or false. */
        BOOL,
        /** No value: the field could not be found. */
        MISSING
    }

    private static final Value MISSING_VALUE = new Value(Kind.MISSING, null);
    private static final Value TRUE = new Value(Kind.BOOL, Boolean.TRUE);
    private static final Value FALSE = new Value(Kind.BOOL, Boolean.FALSE);

    private final Kind kind;
    private final Object payload;

    // Abstraction function:
    //   AF(kind, payload) = the number, text, date or boolean `payload` when kind is
    //                       NUMBER, TEXT, DATE or BOOL; and "no value" when kind is MISSING.
    // Representation invariant:
    //   kind != null
    //   kind == MISSING  <=> payload == null
    //   kind == NUMBER   =>  payload is a BigDecimal with trailing zeros stripped
    //   kind == TEXT     =>  payload is a String
    //   kind == DATE     =>  payload is a LocalDate
    //   kind == BOOL     =>  payload is a Boolean
    // Safety from rep exposure:
    //   Both fields are private and final. BigDecimal, String, LocalDate and Boolean are
    //   immutable, so handing the payload to clients cannot change this Value.

    private Value(Kind kind, Object payload) {
        this.kind = kind;
        this.payload = payload;
        assert checkRep();
    }

    private boolean checkRep() {
        if (kind == null) {
            throw new AssertionError("Value: kind is null");
        }
        boolean ok = switch (kind) {
            case MISSING -> payload == null;
            case NUMBER -> payload instanceof BigDecimal;
            case TEXT -> payload instanceof String;
            case DATE -> payload instanceof LocalDate;
            case BOOL -> payload instanceof Boolean;
        };
        if (!ok) {
            throw new AssertionError("Value: payload does not match kind " + kind);
        }
        return true;
    }

    /**
     * @param n a decimal number, not null
     * @return the NUMBER value n; numbers that differ only in trailing zeros (1.50 and 1.5) are equal
     */
    public static Value number(BigDecimal n) {
        Objects.requireNonNull(n, "n");
        return new Value(Kind.NUMBER, n.stripTrailingZeros());
    }

    /**
     * @param n a whole number
     * @return the NUMBER value n
     */
    public static Value number(long n) {
        return number(BigDecimal.valueOf(n));
    }

    /**
     * @param d a finite double
     * @return the NUMBER value closest to d's decimal string form
     * @throws IllegalArgumentException if d is NaN or infinite
     */
    public static Value number(double d) {
        if (Double.isNaN(d) || Double.isInfinite(d)) {
            throw new IllegalArgumentException("not a finite number: " + d);
        }
        return number(BigDecimal.valueOf(d));
    }

    /**
     * @param s text, not null
     * @return the TEXT value s
     */
    public static Value text(String s) {
        return new Value(Kind.TEXT, Objects.requireNonNull(s, "s"));
    }

    /**
     * @param d a date, not null
     * @return the DATE value d
     */
    public static Value date(LocalDate d) {
        return new Value(Kind.DATE, Objects.requireNonNull(d, "d"));
    }

    /**
     * @param b a boolean
     * @return the BOOL value b
     */
    public static Value bool(boolean b) {
        return b ? TRUE : FALSE;
    }

    /** @return the MISSING value */
    public static Value missing() {
        return MISSING_VALUE;
    }

    /** @return the kind of this value */
    public Kind kind() {
        return kind;
    }

    /** @return true iff this is the MISSING value */
    public boolean isMissing() {
        return kind == Kind.MISSING;
    }

    /**
     * @return the number held by this value
     * @throws IllegalStateException if kind() is not NUMBER
     */
    public BigDecimal asNumber() {
        requireKind(Kind.NUMBER);
        return (BigDecimal) payload;
    }

    /**
     * @return the text held by this value
     * @throws IllegalStateException if kind() is not TEXT
     */
    public String asText() {
        requireKind(Kind.TEXT);
        return (String) payload;
    }

    /**
     * @return the date held by this value
     * @throws IllegalStateException if kind() is not DATE
     */
    public LocalDate asDate() {
        requireKind(Kind.DATE);
        return (LocalDate) payload;
    }

    /**
     * @return the boolean held by this value
     * @throws IllegalStateException if kind() is not BOOL
     */
    public boolean asBool() {
        requireKind(Kind.BOOL);
        return (Boolean) payload;
    }

    private void requireKind(Kind expected) {
        if (kind != expected) {
            throw new IllegalStateException("expected a " + expected + " value but this is " + kind);
        }
    }

    /**
     * @return a human-readable form: a plain decimal (no exponent), the text itself,
     *         an ISO-8601 date, "true"/"false", or "missing"
     */
    public String render() {
        return switch (kind) {
            case NUMBER -> ((BigDecimal) payload).toPlainString();
            case TEXT, DATE, BOOL -> payload.toString();
            case MISSING -> "missing";
        };
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Value other)) {
            return false;
        }
        return kind == other.kind && Objects.equals(payload, other.payload);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, payload);
    }

    @Override
    public String toString() {
        return kind == Kind.TEXT ? "\"" + payload + "\"" : render();
    }
}
