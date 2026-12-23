package io.github.yasaswinivardhireddy.drape.checkout;

import io.github.yasaswinivardhireddy.drape.common.ApiException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CheckoutController {

    private final CheckoutService checkout;
    private final OrderRepository orders;

    public CheckoutController(CheckoutService checkout, OrderRepository orders) {
        this.checkout = checkout;
        this.orders = orders;
    }

    /**
     * Places an order. {@code X-User-Id} stands in for the authenticated user (authentication belongs to the
     * gateway in front of this service).
     */
    @PostMapping("/v1/checkout")
    public ResponseEntity<OrderView> checkout(@RequestHeader("X-User-Id") String userId,
                                              @RequestHeader("Idempotency-Key") String key,
                                              @RequestBody CheckoutRequest request) {
        CheckoutService.Result r = checkout.checkout(userId, key, request);
        return ResponseEntity.status(r.status()).header("Idempotent-Replayed", Boolean.toString(r.replayed()))
                .body(r.order());
    }

    @GetMapping("/v1/orders/{id}")
    public OrderView order(@PathVariable long id, @RequestHeader("X-User-Id") String userId) {
        return orders.find(id).filter(o -> o.userId().equals(userId))
                .orElseThrow(() -> ApiException.notFound("order " + id));
    }
}
