package io.github.yasaswinivardhireddy.drape.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MoneyTest {

    @Test
    void rejectsNegativeAmounts() {
        assertThatThrownBy(() -> Money.ofPaise(-1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rupeesAreHundredPaise() {
        assertThat(Money.ofRupees(1299)).isEqualTo(Money.ofPaise(129_900));
    }

    @Test
    void arithmeticIsExact() {
        assertThat(Money.ofPaise(99_950).plus(Money.ofPaise(50))).isEqualTo(Money.ofRupees(1000));
        assertThat(Money.ofPaise(33_333).times(3)).isEqualTo(Money.ofPaise(99_999));
    }

    @Test
    void subtractionFloorsAtZero() {
        assertThat(Money.ofRupees(100).minusFloorZero(Money.ofRupees(250))).isEqualTo(Money.ZERO);
        assertThat(Money.ofRupees(250).minusFloorZero(Money.ofRupees(100))).isEqualTo(Money.ofRupees(150));
    }

    @ParameterizedTest
    @CsvSource({"99999, 10, 9999", "100, 33, 33", "1, 50, 0", "129900, 100, 129900", "129900, 0, 0"})
    void percentRoundsDown(long paise, int pct, long expected) {
        assertThat(Money.ofPaise(paise).percent(pct)).isEqualTo(Money.ofPaise(expected));
    }

    @Test
    void percentOutOfRangeIsRejected() {
        assertThatThrownBy(() -> Money.ofRupees(1).percent(101)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Money.ofRupees(1).percent(-1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void overflowIsAnErrorNotAWrapAround() {
        assertThatThrownBy(() -> Money.ofPaise(Long.MAX_VALUE).plus(Money.ofPaise(1)))
                .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> Money.ofPaise(Long.MAX_VALUE / 2 + 1).times(2))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    void comparisons() {
        assertThat(Money.ofRupees(5).min(Money.ofRupees(3))).isEqualTo(Money.ofRupees(3));
        assertThat(Money.ofRupees(5).isAtLeast(Money.ofRupees(5))).isTrue();
        assertThat(Money.ofRupees(4).isAtLeast(Money.ofRupees(5))).isFalse();
        assertThat(Money.ZERO.isZero()).isTrue();
    }

    @Test
    void formatsAsRupees() {
        assertThat(Money.ofPaise(129_905)).hasToString("₹1299.05");
    }
}
