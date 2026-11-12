package docagent.model;

/** The kinds of value a document field can hold. */
public enum FieldType {
    /** Free text such as a vendor or party name. */
    TEXT,
    /** An identifier such as an invoice or contract number. */
    ID,
    /** A monetary amount, held as a decimal number. */
    MONEY,
    /** A calendar date. */
    DATE,
    /** A plain number such as a count of days. */
    NUMBER
}
