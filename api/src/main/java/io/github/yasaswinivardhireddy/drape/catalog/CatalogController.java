package io.github.yasaswinivardhireddy.drape.catalog;

import io.github.yasaswinivardhireddy.drape.pdp.StyleDetail;
import io.github.yasaswinivardhireddy.drape.pdp.StyleDetailService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CatalogController {

    private final CatalogService catalog;
    private final StyleDetailService details;

    public CatalogController(CatalogService catalog, StyleDetailService details) {
        this.catalog = catalog;
        this.details = details;
    }

    @PostMapping("/v1/styles")
    @ResponseStatus(HttpStatus.CREATED)
    public StyleDetail create(@Valid @RequestBody StyleDraft draft) {
        return StyleDetail.from(catalog.create(draft));
    }

    /** The product page, served from the Redis cache. */
    @GetMapping("/v1/styles/{id}")
    public StyleDetail get(@PathVariable long id) {
        return details.get(id);
    }

    @PatchMapping("/v1/styles/{id}")
    public StyleDetail patch(@PathVariable long id, @Valid @RequestBody StylePatch patch) {
        return StyleDetail.from(catalog.patch(id, patch));
    }

    @DeleteMapping("/v1/styles/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id) {
        catalog.delete(id);
    }

    @PutMapping("/v1/skus/{skuId}/stock")
    public StyleDetail setStock(@PathVariable String skuId, @Valid @RequestBody StockUpdate body) {
        return StyleDetail.from(catalog.setStock(skuId, body.stock()));
    }

    public record StockUpdate(@Min(0) int stock) {
    }
}
