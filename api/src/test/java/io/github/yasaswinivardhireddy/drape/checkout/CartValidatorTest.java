package io.github.yasaswinivardhireddy.drape.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.yasaswinivardhireddy.drape.common.ApiException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CartValidatorTest {

    CartValidator validator = new CartValidator(3, 5);

    static CheckoutRequest req(String coupon, String bank, String token, CheckoutRequest.Line... lines) {
        return new CheckoutRequest(lines == null ? null : List.of(lines), coupon,
                new CheckoutRequest.Payment(bank, token));
    }

    static CheckoutRequest.Line line(String sku, int qty) {
        return new CheckoutRequest.Line(sku, qty);
    }

    @Test
    void canonicalFormIsSortedBySku() {
        CartValidator.ValidCart c = validator.validate(req(" FLASH200 ", "", "tok_1", line("B", 1), line("A", 2)));
        assertThat(c.lines()).containsExactly(java.util.Map.entry("A", 2), java.util.Map.entry("B", 1));
        assertThat(c.couponCode()).isEqualTo("FLASH200");
        assertThat(c.bank()).isNull();
    }

    @Test
    void hashIgnoresLineOrderButNotContent() {
        String h1 = validator.validate(req(null, "HDFC", "tok", line("A", 1), line("B", 2))).hash();
        String h2 = validator.validate(req(null, "HDFC", "tok", line("B", 2), line("A", 1))).hash();
        String h3 = validator.validate(req(null, "HDFC", "tok", line("B", 3), line("A", 1))).hash();
        String h4 = validator.validate(req("X", "HDFC", "tok", line("B", 2), line("A", 1))).hash();
        assertThat(h1).isEqualTo(h2).hasSize(64);
        assertThat(h3).isNotEqualTo(h1);
        assertThat(h4).isNotEqualTo(h1);
    }

    @Test
    void emptyCartIsRejected() {
        assertThatThrownBy(() -> validator.validate(new CheckoutRequest(List.of(), null, null)))
                .isInstanceOf(ApiException.class).hasMessageContaining("no items");
        assertThatThrownBy(() -> validator.validate(null)).isInstanceOf(ApiException.class);
    }

    @Test
    void quantityBounds() {
        assertThatThrownBy(() -> validator.validate(req(null, null, "t", line("A", 0))))
                .hasMessageContaining("quantity");
        assertThatThrownBy(() -> validator.validate(req(null, null, "t", line("A", 6))))
                .hasMessageContaining("quantity");
        assertThat(validator.validate(req(null, null, "t", line("A", 5))).lines()).containsEntry("A", 5);
    }

    @Test
    void tooManyLines() {
        assertThatThrownBy(() -> validator.validate(
                req(null, null, "t", line("A", 1), line("B", 1), line("C", 1), line("D", 1))))
                .hasMessageContaining("at most 3");
    }

    @Test
    void duplicateSkuLinesAreRejectedNotMerged() {
        assertThatThrownBy(() -> validator.validate(req(null, null, "t", line("A", 1), line("A", 1))))
                .hasMessageContaining("more than once");
    }

    @Test
    void missingSkuOrTokenIsRejected() {
        assertThatThrownBy(() -> validator.validate(req(null, null, "t", line(" ", 1))))
                .hasMessageContaining("skuId");
        assertThatThrownBy(() -> validator.validate(req(null, null, " ", line("A", 1))))
                .hasMessageContaining("payment token");
        assertThatThrownBy(() -> validator.validate(new CheckoutRequest(List.of(line("A", 1)), null, null)))
                .hasMessageContaining("payment token");
    }

    @Test
    void allProblemsAreReportedTogether() {
        List<CheckoutRequest.Line> lines = new ArrayList<>(List.of(line("A", 9), line("A", 1)));
        assertThatThrownBy(() -> validator.validate(new CheckoutRequest(lines, null, null)))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("quantity").hasMessageContaining("more than once")
                .hasMessageContaining("payment token");
    }
}
