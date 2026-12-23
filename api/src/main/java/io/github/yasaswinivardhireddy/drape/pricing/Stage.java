package io.github.yasaswinivardhireddy.drape.pricing;

/** Order in which rules apply: each stage sees the amount left by the stages before it. */
public enum Stage {
    /** MRP to selling price, per style. */
    STYLE,
    /** Item-level promotions such as buy 2 get 1. */
    BUNDLE,
    /** Cart-level coupons, on the amount after item discounts. */
    COUPON,
    /** Payment-instrument offers, on what the card is actually charged. */
    PAYMENT
}
