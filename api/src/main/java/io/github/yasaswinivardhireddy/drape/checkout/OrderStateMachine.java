package io.github.yasaswinivardhireddy.drape.checkout;

import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;

/**
 * The only allowed order transitions:
 *
 * <pre>
 * CREATED  --RESERVE--> RESERVED --PAY--> PAID --CONFIRM--> CONFIRMED
 * CREATED  --CANCEL---> CANCELLED      (out of stock)
 * CREATED  --EXPIRE---> EXPIRED        (abandoned before stock was held)
 * RESERVED --CANCEL---> CANCELLED      (payment declined)
 * RESERVED --EXPIRE---> EXPIRED        (hold timed out)
 * </pre>
 *
 * Persisted transitions are compare-and-set on the current state, so a payment completing and the expiry
 * sweeper racing on the same order cannot both win.
 */
public final class OrderStateMachine {

    public enum Event { RESERVE, PAY, CONFIRM, CANCEL, EXPIRE }

    private static final Map<OrderState, Map<Event, OrderState>> TRANSITIONS = new EnumMap<>(OrderState.class);

    static {
        on(OrderState.CREATED, Event.RESERVE, OrderState.RESERVED);
        on(OrderState.CREATED, Event.CANCEL, OrderState.CANCELLED);
        on(OrderState.CREATED, Event.EXPIRE, OrderState.EXPIRED);
        on(OrderState.RESERVED, Event.PAY, OrderState.PAID);
        on(OrderState.RESERVED, Event.CANCEL, OrderState.CANCELLED);
        on(OrderState.RESERVED, Event.EXPIRE, OrderState.EXPIRED);
        on(OrderState.PAID, Event.CONFIRM, OrderState.CONFIRMED);
    }

    private OrderStateMachine() {
    }

    private static void on(OrderState from, Event e, OrderState to) {
        TRANSITIONS.computeIfAbsent(from, k -> new EnumMap<>(Event.class)).put(e, to);
    }

    public static Optional<OrderState> next(OrderState from, Event e) {
        return Optional.ofNullable(TRANSITIONS.getOrDefault(from, Map.of()).get(e));
    }

    public static OrderState require(OrderState from, Event e) {
        return next(from, e).orElseThrow(() -> new IllegalTransitionException(from, e));
    }

    public static final class IllegalTransitionException extends IllegalStateException {
        public IllegalTransitionException(OrderState from, Event e) {
            super("order in " + from + " cannot " + e);
        }
    }
}
