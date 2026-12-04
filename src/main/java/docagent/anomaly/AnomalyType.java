package docagent.anomaly;

/** Kinds of financial anomaly the platform detects. */
public enum AnomalyType {
    /** The same invoice number was already processed. */
    DUPLICATE_INVOICE_NUMBER,
    /** Same vendor and same total as an earlier invoice with a different number. */
    DUPLICATE_VENDOR_AMOUNT,
    /** Subtotal + tax does not equal the total. */
    TOTAL_MISMATCH,
    /** A mandatory invoice field could not be extracted. */
    MISSING_MANDATORY_FIELD,
    /** The total is far above this vendor's usual amounts. */
    UNUSUAL_AMOUNT,
    /** A date is in the future, out of order, or very old. */
    SUSPICIOUS_DATE
}
