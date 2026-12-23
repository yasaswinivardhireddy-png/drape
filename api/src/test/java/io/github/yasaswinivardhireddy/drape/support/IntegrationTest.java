package io.github.yasaswinivardhireddy.drape.support;

import io.github.yasaswinivardhireddy.drape.catalog.CatalogService;
import io.github.yasaswinivardhireddy.drape.catalog.Style;
import io.github.yasaswinivardhireddy.drape.catalog.StyleDraft;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.elasticsearch.ElasticsearchContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.lifecycle.Startables;

/**
 * Base for integration tests: one set of real PostgreSQL, Redis, Kafka and Elasticsearch containers is started
 * once per JVM and shared by every test class, which also share one Spring context.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "drape.admin.enabled=true",
        "drape.checkout.rate-limit.enabled=false",
        "drape.checkout.reservation-ttl=3s",
        "drape.checkout.sweep-interval=500ms",
        "spring.kafka.consumer.auto-offset-reset=earliest"})
public abstract class IntegrationTest {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.9.1");
    static final ElasticsearchContainer ELASTIC =
            new ElasticsearchContainer("docker.elastic.co/elasticsearch/elasticsearch:8.17.0")
                    .withEnv("xpack.security.enabled", "false")
                    .withEnv("ES_JAVA_OPTS", "-Xms512m -Xmx512m")
                    .withStartupTimeout(Duration.ofMinutes(3));

    static {
        Startables.deepStart(Stream.of(POSTGRES, REDIS, KAFKA, ELASTIC)).join();
    }

    private static final AtomicLong UNIQUE = new AtomicLong(System.nanoTime() % 1_000_000);

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("spring.data.redis.host", REDIS::getHost);
        r.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        r.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        r.add("drape.search.es-url", () -> "http://" + ELASTIC.getHttpHostAddress());
    }

    @Autowired
    protected TestRestTemplate http;

    @Autowired
    protected CatalogService catalog;

    protected static String kafkaBootstrap() {
        return KAFKA.getBootstrapServers();
    }

    protected static String elasticUrl() {
        return "http://" + ELASTIC.getHttpHostAddress();
    }

    protected static String unique(String prefix) {
        return prefix + UNIQUE.incrementAndGet();
    }

    protected static StyleDraft draft(String name, String brand, String category, long mrpRupees, long priceRupees,
                                      List<StyleDraft.SkuDraft> skus) {
        return new StyleDraft(name, brand, category, "Women", "A " + name.toLowerCase() + " for everyday wear",
                mrpRupees * 100, priceRupees * 100, Map.of("fabric", "Cotton"), 10, Instant.parse("2025-01-01T00:00:00Z"),
                skus);
    }

    protected static StyleDraft.SkuDraft sku(String size, String colour, int stock) {
        return new StyleDraft.SkuDraft(size, colour, stock);
    }

    /** A style with sizes S, M, L in Black, each with the given catalog stock. */
    protected Style newStyle(long priceRupees, int stock) {
        return catalog.create(draft(unique("Ribbed Top "), "Northloom", "Tops", priceRupees * 2, priceRupees,
                List.of(sku("S", "Black", stock), sku("M", "Black", stock), sku("L", "Black", stock))));
    }

    protected static void await(Duration timeout, String what, java.util.function.BooleanSupplier ok)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!ok.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("timed out waiting for " + what);
            }
            Thread.sleep(50);
        }
    }
}
