package io.github.yasaswinivardhireddy.drape.checkout;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.yasaswinivardhireddy.drape.catalog.CatalogRepository;
import io.github.yasaswinivardhireddy.drape.catalog.Sku;
import io.github.yasaswinivardhireddy.drape.catalog.Style;
import io.github.yasaswinivardhireddy.drape.checkout.payment.SimulatedPaymentGateway;
import io.github.yasaswinivardhireddy.drape.inventory.StockReservations;
import io.github.yasaswinivardhireddy.drape.support.IntegrationTest;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class CheckoutIT extends IntegrationTest {

    @Autowired
    FlashSaleService flashSale;

    @Autowired
    StockReconciler reconciler;

    @Autowired
    StockReservations reservations;

    @Autowired
    CatalogRepository catalogRepo;

    @Autowired
    OrderRepository orders;

    @Autowired
    SimulatedPaymentGateway payments;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    @Qualifier("tokenBucketScript")
    RedisScript<Long> tokenBucket;

    @Autowired
    Clock clock;

    private ResponseEntity<OrderView> checkout(String user, String key, Map<String, Integer> cart, String token) {
        HttpHeaders h = new HttpHeaders();
        h.set("X-User-Id", user);
        h.set("Idempotency-Key", key);
        List<CheckoutRequest.Line> lines = new ArrayList<>();
        cart.forEach((sku, qty) -> lines.add(new CheckoutRequest.Line(sku, qty)));
        var body = new CheckoutRequest(lines, null, new CheckoutRequest.Payment(null, token));
        return http.postForEntity("/v1/checkout", new HttpEntity<>(body, h), OrderView.class);
    }

    private static String skuOf(Style s, String size) {
        return Sku.idFor(s.id(), "Black", size);
    }

    @Test
    void confirmedOrderTakesStockOutOfRedisAndPostgres() {
        Style s = newStyle(799, 50);
        String m = skuOf(s, "M");
        flashSale.load(Map.of(m, 10));

        var res = checkout(unique("u"), "k1", Map.of(m, 3), "tok_ok");

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(res.getBody().state()).isEqualTo(OrderState.CONFIRMED);
        assertThat(res.getBody().payablePaise()).isEqualTo(3 * 799_00L);
        assertThat(reservations.available(m)).isEqualTo(7);
        assertThat(catalogRepo.findSku(m).orElseThrow().stock()).isEqualTo(7);
        assertThat(res.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("false");
    }

    @Test
    void retryWithTheSameKeyReturnsTheSameOrderAndChargesOnce() {
        Style s = newStyle(500, 50);
        String m = skuOf(s, "M");
        flashSale.load(Map.of(m, 10));
        String user = unique("u");
        long capturesBefore = payments.stats().captures();

        var first = checkout(user, "retry-me", Map.of(m, 2), "tok_ok");
        var second = checkout(user, "retry-me", Map.of(m, 2), "tok_ok");

        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(second.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(second.getBody().orderId()).isEqualTo(first.getBody().orderId());
        assertThat(reservations.available(m)).isEqualTo(8);
        assertThat(payments.stats().captures() - capturesBefore).isEqualTo(1);
        // the same key for a different cart is a client bug, not a replay
        assertThat(checkout(user, "retry-me", Map.of(m, 1), "tok_ok").getStatusCode())
                .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
    }

    @Test
    void concurrentDuplicatesOfOneRequestCreateOneOrder() throws Exception {
        Style s = newStyle(500, 50);
        String m = skuOf(s, "M");
        flashSale.load(Map.of(m, 10));
        String user = unique("u");
        List<ResponseEntity<OrderView>> results = race(20, i -> checkout(user, "double-click", Map.of(m, 1), "tok_ok"));

        Set<Long> ids = new HashSet<>();
        results.forEach(r -> ids.add(r.getBody().orderId()));
        assertThat(ids).hasSize(1);
        assertThat(results).filteredOn(r -> r.getStatusCode() == HttpStatus.CREATED).hasSize(1);
        assertThat(reservations.available(m)).isEqualTo(9);
        assertThat(orders.duplicateKeys()).isZero();
    }

    @Test
    void hotSkuNeverOversellsUnderContention() throws Exception {
        Style s = newStyle(999, 100);
        String m = skuOf(s, "M");
        String l = skuOf(s, "L");
        flashSale.load(Map.of(m, 25, l, 40));

        // 300 buyers: half buy M only, half buy M+L together (all-or-nothing)
        List<ResponseEntity<OrderView>> results = race(300, i -> checkout(unique("buyer"), "k",
                i % 2 == 0 ? Map.of(m, 1) : Map.of(m, 1, l, 2), "tok_ok"));

        long confirmed = results.stream().filter(r -> r.getStatusCode() == HttpStatus.CREATED).count();
        long soldOut = results.stream().filter(r -> r.getStatusCode() == HttpStatus.CONFLICT).count();
        assertThat(confirmed).isEqualTo(25);
        assertThat(confirmed + soldOut).isEqualTo(300);
        assertThat(reservations.available(m)).isZero();
        long multiSku = results.stream().filter(r -> r.getStatusCode() == HttpStatus.CREATED)
                .filter(r -> r.getBody().lines().size() == 2).count();
        assertThat(reservations.available(l)).isEqualTo(40 - 2 * multiSku);
        // loading the sale set the catalog stock to the sale quantity; confirmed orders take it down to zero
        assertThat(catalogRepo.findSku(m).orElseThrow().stock()).isZero();
        assertThat(catalogRepo.findSku(l).orElseThrow().stock()).isEqualTo((int) (40 - 2 * multiSku));
        assertThat(reconciler.reconcile().ok()).isTrue();
    }

    @Test
    void multiSkuCartIsAllOrNothing() {
        Style s = newStyle(400, 100);
        String m = skuOf(s, "M");
        String l = skuOf(s, "L");
        flashSale.load(Map.of(m, 5, l, 1));

        var res = checkout(unique("u"), "k", Map.of(m, 2, l, 2), "tok_ok");

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(res.getBody().state()).isEqualTo(OrderState.CANCELLED);
        assertThat(res.getBody().failureReason()).contains(l);
        assertThat(reservations.available(m)).isEqualTo(5);
        assertThat(reservations.available(l)).isEqualTo(1);
    }

    @Test
    void declinedPaymentReleasesTheHold() {
        Style s = newStyle(400, 100);
        String m = skuOf(s, "M");
        flashSale.load(Map.of(m, 5));

        var res = checkout(unique("u"), "k", Map.of(m, 2), "tok_decline");

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.PAYMENT_REQUIRED);
        assertThat(res.getBody().state()).isEqualTo(OrderState.CANCELLED);
        assertThat(reservations.available(m)).isEqualTo(5);
    }

    @Test
    void abandonedCheckoutExpiresAndStockReturns() throws Exception {
        Style s = newStyle(400, 100);
        String m = skuOf(s, "M");
        flashSale.load(Map.of(m, 5));
        String user = unique("u");

        var res = checkout(user, "k", Map.of(m, 3), "tok_abandon");
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(res.getBody().state()).isEqualTo(OrderState.RESERVED);
        assertThat(reservations.available(m)).isEqualTo(2);

        long id = res.getBody().orderId();
        await(Duration.ofSeconds(15), "sweeper to expire the hold",
                () -> orders.state(id).orElseThrow() == OrderState.EXPIRED);
        assertThat(reservations.available(m)).isEqualTo(5);
        assertThat(reservations.held(id)).isEmpty();
        assertThat(checkout(user, "k", Map.of(m, 3), "tok_abandon").getBody().state()).isEqualTo(OrderState.EXPIRED);
        assertThat(reconciler.reconcile().ok()).isTrue();
    }

    @Test
    void unknownOrNotOnSaleSkusAreRejected() {
        Style s = newStyle(400, 100);
        assertThat(checkout(unique("u"), "k", Map.of("nope-1", 1), "tok_ok").getStatusCode().is4xxClientError())
                .isTrue();
        // in the catalog but never loaded into the flash sale: no Redis stock
        assertThat(checkout(unique("u"), "k", Map.of(skuOf(s, "S"), 1), "tok_ok").getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void tokenBucketLimitsBurstsPerUser() {
        var limiter = new CheckoutRateLimiter(redis, tokenBucket, clock, true, 5, 0.001);
        String user = unique("burst");
        int allowed = 0;
        for (int i = 0; i < 20; i++) {
            allowed += limiter.tryAcquire(user) ? 1 : 0;
        }
        assertThat(allowed).isEqualTo(5);
        assertThat(limiter.tryAcquire(unique("other"))).isTrue();
    }

    @Test
    void ordersAreVisibleOnlyToTheirOwner() {
        Style s = newStyle(300, 100);
        String m = skuOf(s, "M");
        flashSale.load(Map.of(m, 5));
        String user = unique("u");
        long id = checkout(user, "k", Map.of(m, 1), "tok_ok").getBody().orderId();

        HttpHeaders mine = new HttpHeaders();
        mine.set("X-User-Id", user);
        HttpHeaders theirs = new HttpHeaders();
        theirs.set("X-User-Id", "someone-else");
        assertThat(http.exchange("/v1/orders/" + id, org.springframework.http.HttpMethod.GET,
                new HttpEntity<>(mine), OrderView.class).getBody().state()).isEqualTo(OrderState.CONFIRMED);
        assertThat(http.exchange("/v1/orders/" + id, org.springframework.http.HttpMethod.GET,
                new HttpEntity<>(theirs), String.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    private static <T> List<T> race(int n, java.util.function.IntFunction<T> call) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                int idx = i;
                futures.add(pool.submit(() -> {
                    start.await();
                    return call.apply(idx);
                }));
            }
            start.countDown();
            List<T> out = new ArrayList<>();
            for (Future<T> f : futures) {
                out.add(f.get());
            }
            return out;
        }
    }
}
