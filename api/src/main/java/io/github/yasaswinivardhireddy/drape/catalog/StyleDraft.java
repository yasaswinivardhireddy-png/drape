package io.github.yasaswinivardhireddy.drape.catalog;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** A new style as submitted by a seller or the catalog team. */
public record StyleDraft(
        @NotBlank @Size(max = 200) String name,
        @NotBlank @Size(max = 80) String brand,
        @NotBlank @Size(max = 80) String category,
        @NotBlank String gender,
        @Size(max = 2000) String description,
        @Positive long mrpPaise,
        @Positive long pricePaise,
        Map<String, String> attributes,
        @PositiveOrZero int popularity,
        Instant createdAt,
        @NotEmpty @Size(max = 40) List<@Valid SkuDraft> skus) {

    public record SkuDraft(@NotBlank @Size(max = 20) String size, @NotBlank @Size(max = 40) String colour,
                           @Min(0) @Max(1_000_000) int stock) {
    }
}
