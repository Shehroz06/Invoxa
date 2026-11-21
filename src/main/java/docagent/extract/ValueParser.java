package docagent.extract;

import docagent.model.FieldType;
import docagent.model.Value;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns raw document text into typed values. All methods are pure functions (no state),
 * so the class is trivially thread-safe.
 */
public final class ValueParser {

    private ValueParser() {
    }

    private static final Pattern DIGIT = Pattern.compile("\\d");
    private static final Pattern NUMBER = Pattern.compile("-?(?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d+)?");
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9](?:[A-Za-z0-9/_.#-]*[A-Za-z0-9])?");
    // BUG-02 fix: a '-' directly before a digit is a minus sign, not a separator.
    private static final Pattern LEADING_SEPARATORS = Pattern.compile("^(?:[\\s:#=.|]|-(?!\\d))+");

    private static final Pattern ISO = Pattern.compile("\\b(\\d{4})-(\\d{1,2})-(\\d{1,2})\\b");
    private static final Pattern DMY_SLASH = Pattern.compile("\\b(\\d{1,2})/(\\d{1,2})/(\\d{4})\\b");
    private static final Pattern D_MONTH_Y = Pattern.compile(
            "\\b(\\d{1,2})(?:st|nd|rd|th)?[\\s-]+([A-Za-z]{3,9})\\.?,?[\\s-]+(\\d{4})\\b");
    private static final Pattern MONTH_D_Y = Pattern.compile(
            "\\b([A-Za-z]{3,9})\\.?\\s+(\\d{1,2})(?:st|nd|rd|th)?,?\\s+(\\d{4})\\b");
    private static final List<String> MONTHS = List.of("january", "february", "march", "april", "may", "june",
            "july", "august", "september", "october", "november", "december");

    /**
     * @param raw  text that contains a value; not null
     * @param type the type to read
     * @return the first value of the given type found in raw, or empty if there is none
     */
    public static Optional<Value> parse(String raw, FieldType type) {
        Objects.requireNonNull(raw, "raw");
        Objects.requireNonNull(type, "type");
        return switch (type) {
            case MONEY -> parseMoney(raw).map(Value::number);
            case NUMBER -> parseNumber(raw).map(Value::number);
            case DATE -> parseDate(raw).map(Value::date);
            case ID -> parseId(raw).map(Value::text);
            case TEXT -> parseText(raw).map(Value::text);
        };
    }

    /**
     * Reads a money amount such as "1,250.00", "USD 1250", "Rs. 3,060.00" or "-500.00".
     *
     * @param raw text containing the amount; not null
     * @return the first amount in raw, with thousands separators removed;
     *         empty if and only if raw contains no digit
     */
    public static Optional<BigDecimal> parseMoney(String raw) {
        // BUG-01 fix: find the first well-formed number instead of deleting every non-digit
        // character, which glued the dot of "Rs." and any second number onto the amount.
        Matcher m = NUMBER.matcher(raw);
        Optional<BigDecimal> result = m.find()
                ? Optional.of(new BigDecimal(m.group().replace(",", "")))
                : Optional.empty();
        // Postcondition (runtime assertion): text with a digit in it always yields an amount.
        assert result.isPresent() == DIGIT.matcher(raw).find()
                : "parseMoney postcondition violated for \"" + raw + "\"";
        return result;
    }

    /**
     * Reads a plain number such as "30", "30 days" or "1,200.5".
     *
     * @param raw text containing the number; not null
     * @return the first number in raw, with thousands separators removed; empty iff raw contains no digit
     */
    public static Optional<BigDecimal> parseNumber(String raw) {
        Matcher m = NUMBER.matcher(raw);
        return m.find() ? Optional.of(new BigDecimal(m.group().replace(",", ""))) : Optional.empty();
    }

    /**
     * Reads a calendar date written as 2026-11-02, 02/11/2026 (day first), 2 November 2026,
     * 2-Nov-2026 or November 2, 2026.
     *
     * @param raw text containing the date; not null
     * @return the first valid date in raw (formats tried in the order listed above);
     *         empty if raw holds no valid date (e.g. 31/02/2026 is not valid)
     */
    public static Optional<LocalDate> parseDate(String raw) {
        Matcher m = ISO.matcher(raw);
        while (m.find()) {
            Optional<LocalDate> d = date(m.group(1), m.group(2), m.group(3));
            if (d.isPresent()) {
                return d;
            }
        }
        m = DMY_SLASH.matcher(raw);
        while (m.find()) {
            Optional<LocalDate> d = date(m.group(3), m.group(2), m.group(1));
            if (d.isPresent()) {
                return d;
            }
        }
        Matcher m1 = D_MONTH_Y.matcher(raw);
        while (m1.find()) {
            Optional<LocalDate> d = month(m1.group(2)).flatMap(mon -> date(m1.group(3), mon, m1.group(1)));
            if (d.isPresent()) {
                return d;
            }
        }
        Matcher m2 = MONTH_D_Y.matcher(raw);
        while (m2.find()) {
            Optional<LocalDate> d = month(m2.group(1)).flatMap(mon -> date(m2.group(3), mon, m2.group(2)));
            if (d.isPresent()) {
                return d;
            }
        }
        return Optional.empty();
    }

    private static Optional<String> month(String word) {
        String w = word.toLowerCase(Locale.ROOT);
        for (int i = 0; i < MONTHS.size(); i++) {
            if (w.length() >= 3 && MONTHS.get(i).startsWith(w)) {
                return Optional.of(Integer.toString(i + 1));
            }
        }
        return Optional.empty();
    }

    private static Optional<LocalDate> date(String year, String month, String day) {
        try {
            return Optional.of(LocalDate.of(Integer.parseInt(year), Integer.parseInt(month), Integer.parseInt(day)));
        } catch (DateTimeException | NumberFormatException e) {
            return Optional.empty();
        }
    }

    /**
     * Reads an identifier such as "INV-1001", "ST/2026/77" or "CTR-2001".
     *
     * @param raw text starting with (or containing) the identifier; not null
     * @return the first run of letters, digits and the separators / _ . # - that starts and
     *         ends with a letter or digit; empty if raw has no letter or digit
     */
    public static Optional<String> parseId(String raw) {
        Matcher m = ID.matcher(raw);
        return m.find() ? Optional.of(m.group()) : Optional.empty();
    }

    /**
     * Reads free text such as a company name.
     *
     * @param raw text; not null
     * @return raw without leading separators (spaces, ':', '#', '=', '.', '|', '-') and without
     *         trailing spaces; empty if nothing is left
     */
    public static Optional<String> parseText(String raw) {
        String s = stripSeparators(raw);
        return s.isEmpty() ? Optional.empty() : Optional.of(s);
    }

    /**
     * @param s text; not null
     * @return s without leading separator characters (spaces, ':', '#', '=', '.', '|', and '-'
     *         unless the '-' is directly followed by a digit, where it is a minus sign) and
     *         without trailing whitespace
     */
    public static String stripSeparators(String s) {
        String result = LEADING_SEPARATORS.matcher(s).replaceFirst("").strip();
        // Postcondition (runtime assertion): a minus sign in front of the first number survives.
        assert !s.matches("^[\\s:#=.|]*-\\d.*") || result.startsWith("-")
                : "stripSeparators lost a minus sign in \"" + s + "\"";
        return result;
    }
}
