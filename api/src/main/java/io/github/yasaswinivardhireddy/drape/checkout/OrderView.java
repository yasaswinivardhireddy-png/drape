package io.github.yasaswinivardhireddy.drape.checkout;

import io.github.yasaswinivardhireddy.drape.pricing.Adjustment;
import java.time.Instant;
import java.util.List;

/** An order as returned by the API. */
public record OrderView(long orderId, String userId, OrderState state, List<Line> lines, Long mrpPaise,
                        Long payablePaise, List<Adjustment> adjustments, String failureReason,
                        Instant reservedUntil, Instant createdAt) {

    public record Line(String skuId, int qty, long unitPricePaise) {
    }
}
