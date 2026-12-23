package io.github.yasaswinivardhireddy.drape.pdp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Drops product pages from the cache when the catalog changes (every API instance shares one Redis). */
@Component
@ConditionalOnProperty(name = "drape.pdp.invalidation-enabled", havingValue = "true", matchIfMissing = true)
public class CatalogChangeListener {

    private static final Logger log = LoggerFactory.getLogger(CatalogChangeListener.class);

    private final PdpCache cache;
    private final ObjectMapper json;

    public CatalogChangeListener(PdpCache cache, ObjectMapper json) {
        this.cache = cache;
        this.json = json;
    }

    @KafkaListener(topics = "${drape.catalog.topic}", groupId = "drape-pdp-cache", batch = "true")
    public void onChanges(List<ConsumerRecord<String, String>> records) {
        for (ConsumerRecord<String, String> r : records) {
            try {
                JsonNode e = json.readTree(r.value());
                cache.invalidate(e.path("styleId").asLong(), e.path("version").asLong());
            } catch (Exception ex) {
                log.warn("skipping unreadable catalog event at offset {}: {}", r.offset(), ex.toString());
            }
        }
    }
}
