package io.github.yasaswinivardhireddy.drape.search;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SearchController {

    private final SearchService search;

    public SearchController(SearchService search) {
        this.search = search;
    }

    /** Example: {@code /v1/search?q=blue jeens&size=32&brand=Denimora&minDiscount=30&sort=price_asc}. */
    @GetMapping("/v1/search")
    public SearchResponse search(@RequestParam(required = false) String q,
                                 @RequestParam(name = "brand", required = false) List<String> brands,
                                 @RequestParam(name = "category", required = false) List<String> categories,
                                 @RequestParam(name = "gender", required = false) List<String> genders,
                                 @RequestParam(name = "size", required = false) List<String> sizes,
                                 @RequestParam(name = "colour", required = false) List<String> colours,
                                 @RequestParam(required = false) Long minPrice,
                                 @RequestParam(required = false) Long maxPrice,
                                 @RequestParam(required = false) Integer minDiscount,
                                 @RequestParam(required = false) String sort,
                                 @RequestParam(defaultValue = "24") int pageSize,
                                 @RequestParam(required = false) String cursor,
                                 @RequestParam(defaultValue = "false") boolean includeOutOfStock) {
        return search.search(new SearchRequest(q, brands, categories, genders, sizes, colours, minPrice, maxPrice,
                minDiscount, SortOption.parse(sort), pageSize, cursor, includeOutOfStock));
    }
}
