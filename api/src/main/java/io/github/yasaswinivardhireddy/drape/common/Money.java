package io.github.yasaswinivardhireddy.drape.common;

/**
 * An amount in Indian paise. Integer arithmetic only, so totals never drift; percentages round down
 * (in the customer's favour for prices, in the store's favour for discounts, consistently).
 */
public record Money(long paise) implements Comparable<Money> {

    public static final Money ZERO = new Money(0);

    public Money {
        if (paise < 0) {
            throw new IllegalArgumentException("money cannot be negative: " + paise);
        }
    }

    public static Money ofPaise(long paise) {
        return new Money(paise);
    }

    public static Money ofRupees(long rupees) {
        return new Money(Math.multiplyExact(rupees, 100));
    }

    public Money plus(Money other) {
        return new Money(Math.addExact(paise, other.paise));
    }

    /** Subtracts, flooring at zero: a discount can never make a price negative. */
    public Money minusFloorZero(Money other) {
        return new Money(Math.max(0, paise - other.paise));
    }

    public Money times(int quantity) {
        return new Money(Math.multiplyExact(paise, quantity));
    }

    /** {@code percent}% of this amount, rounded down to the paisa. */
    public Money percent(int percent) {
        if (percent < 0 || percent > 100) {
            throw new IllegalArgumentException("percent out of range: " + percent);
        }
        return new Money(Math.multiplyExact(paise, percent) / 100);
    }

    public Money min(Money other) {
        return paise <= other.paise ? this : other;
    }

    public boolean isAtLeast(Money other) {
        return paise >= other.paise;
    }

    public boolean isZero() {
        return paise == 0;
    }

    @Override
    public int compareTo(Money o) {
        return Long.compare(paise, o.paise);
    }

    @Override
    public String toString() {
        return "₹" + (paise / 100) + "." + String.format("%02d", paise % 100);
    }
}
