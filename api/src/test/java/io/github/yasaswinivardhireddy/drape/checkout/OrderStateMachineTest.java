package io.github.yasaswinivardhireddy.drape.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.yasaswinivardhireddy.drape.checkout.OrderStateMachine.Event;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class OrderStateMachineTest {

    static final Map<OrderState, Map<Event, OrderState>> ALLOWED = Map.of(
            OrderState.CREATED, Map.of(Event.RESERVE, OrderState.RESERVED, Event.CANCEL, OrderState.CANCELLED,
                    Event.EXPIRE, OrderState.EXPIRED),
            OrderState.RESERVED, Map.of(Event.PAY, OrderState.PAID, Event.CANCEL, OrderState.CANCELLED,
                    Event.EXPIRE, OrderState.EXPIRED),
            OrderState.PAID, Map.of(Event.CONFIRM, OrderState.CONFIRMED));

    /** Every (state, event) pair: 6 x 5 = 30 cases. */
    static Stream<Arguments> everyPair() {
        List<Arguments> out = new ArrayList<>();
        for (OrderState s : OrderState.values()) {
            for (Event e : Event.values()) {
                out.add(Arguments.of(s, e));
            }
        }
        return out.stream();
    }

    @ParameterizedTest(name = "{0} --{1}-->")
    @MethodSource("everyPair")
    void transitionTableIsExactlyTheDocumentedOne(OrderState from, Event e) {
        OrderState expected = ALLOWED.getOrDefault(from, Map.of()).get(e);
        assertThat(OrderStateMachine.next(from, e)).isEqualTo(Optional.ofNullable(expected));
        if (expected == null) {
            assertThatThrownBy(() -> OrderStateMachine.require(from, e))
                    .isInstanceOf(OrderStateMachine.IllegalTransitionException.class)
                    .hasMessageContaining(from.name());
        } else {
            assertThat(OrderStateMachine.require(from, e)).isEqualTo(expected);
        }
    }

    @Test
    void terminalStatesHaveNoWayOut() {
        for (OrderState s : OrderState.values()) {
            boolean hasExit = Stream.of(Event.values()).anyMatch(e -> OrderStateMachine.next(s, e).isPresent());
            assertThat(hasExit).as(s.name()).isEqualTo(!s.terminal());
        }
    }

    @Test
    void paidCannotBeCancelledOrExpired() {
        // once money is captured the units are sold; only CONFIRM can follow
        assertThat(OrderStateMachine.next(OrderState.PAID, Event.EXPIRE)).isEmpty();
        assertThat(OrderStateMachine.next(OrderState.PAID, Event.CANCEL)).isEmpty();
    }

    @Test
    void everyStateIsReachableFromCreated() {
        Set<OrderState> seen = EnumSet.of(OrderState.CREATED);
        List<OrderState> frontier = new ArrayList<>(seen);
        while (!frontier.isEmpty()) {
            OrderState s = frontier.removeLast();
            for (Event e : Event.values()) {
                OrderStateMachine.next(s, e).filter(seen::add).ifPresent(frontier::add);
            }
        }
        assertThat(seen).containsExactlyInAnyOrder(OrderState.values());
    }

    @Test
    void soldStates() {
        assertThat(OrderState.SOLD).containsExactlyInAnyOrder(OrderState.PAID, OrderState.CONFIRMED);
    }
}
