package io.github.yasaswinivardhireddy.drape.pricing;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PricingController {

    private final CartPricer pricer;

    public PricingController(CartPricer pricer) {
        this.pricer = pricer;
    }

    /** Shows the best price for a cart without placing an order. */
    @PostMapping("/v1/cart/price")
    public PriceBreakdownView price(@RequestBody CartPriceRequest req) {
        Map<String, Integer> lines = new LinkedHashMap<>();
        req.items().forEach(i -> lines.merge(i.skuId(), i.qty(), Integer::sum));
        PriceBreakdown b = pricer.price(lines, req.couponCode(), req.bank()).breakdown();
        return new PriceBreakdownView(b.mrpTotal().paise(), b.payable().paise(), b.savings().paise(),
                b.adjustments().stream().map(a -> new PriceBreakdownView.Line(a.ruleId(), a.stage(),
                        a.description(), a.amount().paise())).toList());
    }

    public record CartPriceRequest(List<Item> items, String couponCode, String bank) {
        public record Item(String skuId, int qty) {
        }
    }

    public record PriceBreakdownView(long mrpPaise, long payablePaise, long savingsPaise, List<Line> adjustments) {
        public record Line(String rule, Stage stage, String description, long amountPaise) {
        }
    }
}
