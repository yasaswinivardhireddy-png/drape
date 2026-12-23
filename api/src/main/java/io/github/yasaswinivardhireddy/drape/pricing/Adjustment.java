package io.github.yasaswinivardhireddy.drape.pricing;

import io.github.yasaswinivardhireddy.drape.common.Money;

/** A discount a rule granted. */
public record Adjustment(String ruleId, Stage stage, String description, Money amount) {
}
