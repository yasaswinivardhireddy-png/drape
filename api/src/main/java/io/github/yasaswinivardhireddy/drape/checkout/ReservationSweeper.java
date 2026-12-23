package io.github.yasaswinivardhireddy.drape.checkout;

import io.github.yasaswinivardhireddy.drape.checkout.OrderStateMachine.Event;
import io.github.yasaswinivardhireddy.drape.inventory.StockReservations;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Settles holds whose deadline passed: unpaid orders are EXPIRED and their units go back on sale; paid
 * orders keep their units. Safe to run on every instance at once: order transitions are compare-and-set and
 * the Redis scripts are idempotent.
 */
@Component
public class ReservationSweeper {

    private static final Logger log = LoggerFactory.getLogger(ReservationSweeper.class);

    private final StockReservations reservations;
    private final OrderRepository orders;
    private final Clock clock;
    private final Duration holdTtl;
    private final Counter expired;

    public ReservationSweeper(StockReservations reservations, OrderRepository orders, Clock clock,
                              @Value("${drape.checkout.reservation-ttl:5m}") Duration holdTtl, MeterRegistry meters) {
        this.reservations = reservations;
        this.orders = orders;
        this.clock = clock;
        this.holdTtl = holdTtl;
        this.expired = Counter.builder("drape.reservations.expired").register(meters);
    }

    @Scheduled(fixedDelayString = "${drape.checkout.sweep-interval:1s}")
    public void scheduled() {
        try {
            sweep();
        } catch (RuntimeException e) {
            log.warn("reservation sweep failed: {}", e.toString());
        }
    }

    /** @return number of orders settled */
    public int sweep() {
        int n = 0;
        for (Long orderId : reservations.expiredBefore(clock.instant(), 500)) {
            settle(orderId);
            n++;
        }
        // orders that never got as far as holding stock (for example the instance died right after the insert)
        for (Long orderId : orders.createdBefore(clock.instant().minus(holdTtl.multipliedBy(2)), 500)) {
            if (orders.transition(orderId, OrderState.CREATED, Event.EXPIRE, "abandoned")) {
                reservations.release(orderId);
                n++;
            }
        }
        return n;
    }

    void settle(long orderId) {
        for (int attempt = 0; attempt < 3; attempt++) {
            Optional<OrderState> state = orders.state(orderId);
            if (state.isEmpty()) {
                reservations.release(orderId);
                return;
            }
            switch (state.get()) {
                case CREATED, RESERVED -> {
                    if (orders.transition(orderId, state.get(), Event.EXPIRE, "hold_expired")) {
                        reservations.release(orderId);
                        expired.increment();
                        return;
                    }
                    // the order moved on concurrently (for example it was just paid); look again
                }
                case PAID, CONFIRMED -> {
                    reservations.commit(orderId);
                    return;
                }
                case CANCELLED, EXPIRED -> {
                    reservations.release(orderId);
                    return;
                }
                default -> throw new IllegalStateException();
            }
        }
    }
}
