package io.github.yasaswinivardhireddy.drape.pricing;

import io.github.yasaswinivardhireddy.drape.catalog.CatalogRepository;
import io.github.yasaswinivardhireddy.drape.common.ApiException;
import io.github.yasaswinivardhireddy.drape.common.Money;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Prices a cart of SKU ids and quantities with current catalog prices. */
@Service
public class CartPricer {

    private final CatalogRepository catalog;
    private final PricingEngine engine;

    public CartPricer(CatalogRepository catalog, PricingEngine engine) {
        this.catalog = catalog;
        this.engine = engine;
    }

    public Priced price(Map<String, Integer> qtyBySku, String couponCode, String bank) {
        Map<String, CatalogRepository.SellableSku> skus = catalog.findSellable(qtyBySku.keySet());
        List<CartItem> items = new ArrayList<>();
        for (Map.Entry<String, Integer> e : qtyBySku.entrySet()) {
            CatalogRepository.SellableSku s = skus.get(e.getKey());
            if (s == null) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "unknown_sku", "no such SKU: " + e.getKey());
            }
            items.add(new CartItem(s.skuId(), s.styleId(), s.brand(), s.category(), Money.ofPaise(s.mrpPaise()),
                    Money.ofPaise(s.pricePaise()), e.getValue()));
        }
        return new Priced(items, engine.price(new PricingRequest(items, couponCode, bank)));
    }

    public record Priced(List<CartItem> items, PriceBreakdown breakdown) {
    }
}
