package io.github.yasaswinivardhireddy.drape.catalog;

import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.Map;

/** A partial update; null fields are left unchanged. */
public record StylePatch(
        @Size(max = 200) String name,
        @Size(max = 2000) String description,
        @Positive Long mrpPaise,
        @Positive Long pricePaise,
        @PositiveOrZero Integer popularity,
        Map<String, String> attributes) {
}
