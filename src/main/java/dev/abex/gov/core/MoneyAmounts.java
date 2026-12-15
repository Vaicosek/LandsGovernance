package dev.abex.gov.core;

import java.math.BigDecimal;

/** Player-entered money must be representable in cents before reaching any economy provider. */
public final class MoneyAmounts {
    private MoneyAmounts() {}
    public static final String HELP = "Use at least 0.01 with at most 2 decimal places, e.g. 1.25.";
    public static boolean positive(double amount) {
        return Double.isFinite(amount) && amount >= 0.01
                && BigDecimal.valueOf(amount).stripTrailingZeros().scale() <= 2;
    }
    /** Normalize accumulated treasury arithmetic to the economy's cent precision. */
    public static double cents(double amount) {
        return Double.isFinite(amount) ? BigDecimal.valueOf(amount).setScale(2, java.math.RoundingMode.HALF_UP).doubleValue() : amount;
    }
    public static boolean optional(double amount) { return amount == 0 || positive(amount); }
    public static boolean price(double amount) { return amount == -1 || positive(amount) && amount <= 1_000_000; }
}
