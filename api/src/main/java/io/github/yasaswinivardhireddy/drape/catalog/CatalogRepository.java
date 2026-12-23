package io.github.yasaswinivardhireddy.drape.catalog;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class CatalogRepository {

    private static final String STYLE_COLUMNS = "id, name, brand, category, gender, description, mrp_paise, price_paise, "
            + "attributes::text AS attributes, popularity, version, created_at, updated_at";

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final ObjectMapper json;

    public CatalogRepository(JdbcTemplate jdbc, NamedParameterJdbcTemplate named, ObjectMapper json) {
        this.jdbc = jdbc;
        this.named = named;
        this.json = json;
    }

    public List<Long> allocateIds(int n) {
        return jdbc.queryForList("SELECT nextval('style_id_seq') FROM generate_series(1, ?)", Long.class, n);
    }

    public void insertStyles(List<Style> styles) {
        jdbc.batchUpdate("""
                INSERT INTO style (id, name, brand, category, gender, description, mrp_paise, price_paise, attributes,
                                   popularity, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?)""", styles, 500, (ps, s) -> {
            ps.setLong(1, s.id());
            ps.setString(2, s.name());
            ps.setString(3, s.brand());
            ps.setString(4, s.category());
            ps.setString(5, s.gender());
            ps.setString(6, s.description());
            ps.setLong(7, s.mrpPaise());
            ps.setLong(8, s.pricePaise());
            ps.setString(9, toJson(s.attributes()));
            ps.setInt(10, s.popularity());
            ps.setLong(11, s.version());
            ps.setTimestamp(12, Timestamp.from(s.createdAt()));
            ps.setTimestamp(13, Timestamp.from(s.updatedAt()));
        });
    }

    public void insertSkus(List<Sku> skus) {
        jdbc.batchUpdate("INSERT INTO sku (sku_id, style_id, size, colour, stock) VALUES (?, ?, ?, ?, ?)", skus, 1000,
                (ps, k) -> {
                    ps.setString(1, k.skuId());
                    ps.setLong(2, k.styleId());
                    ps.setString(3, k.size());
                    ps.setString(4, k.colour());
                    ps.setInt(5, k.stock());
                });
    }

    public Optional<Style> find(long id) {
        return findStyle("SELECT " + STYLE_COLUMNS + " FROM style WHERE id = ? AND NOT deleted", id);
    }

    /** Reads the style and locks its row: every change to a style is serialized through this lock. */
    public Optional<Style> findForUpdate(long id) {
        return findStyle("SELECT " + STYLE_COLUMNS + " FROM style WHERE id = ? AND NOT deleted FOR UPDATE", id);
    }

    private Optional<Style> findStyle(String sql, long id) {
        List<Style> rows = jdbc.query(sql, this::mapStyle, id);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(rows.getFirst().withSkus(skusOf(id)));
    }

    public List<Sku> skusOf(long styleId) {
        return jdbc.query("SELECT sku_id, style_id, size, colour, stock FROM sku WHERE style_id = ? ORDER BY sku_id",
                CatalogRepository::mapSku, styleId);
    }

    public void update(Style s) {
        jdbc.update("""
                UPDATE style SET name = ?, description = ?, mrp_paise = ?, price_paise = ?, attributes = ?::jsonb,
                       popularity = ?, version = ?, updated_at = ?
                WHERE id = ?""", s.name(), s.description(), s.mrpPaise(), s.pricePaise(), toJson(s.attributes()),
                s.popularity(), s.version(), Timestamp.from(s.updatedAt()), s.id());
    }

    public void markDeleted(long id, long version, Instant at) {
        jdbc.update("UPDATE style SET deleted = TRUE, version = ?, updated_at = ? WHERE id = ?", version,
                Timestamp.from(at), id);
    }

    public void setStock(String skuId, int stock) {
        jdbc.update("UPDATE sku SET stock = ? WHERE sku_id = ?", stock, skuId);
    }

    /** Fails (check constraint) rather than letting stock go negative. */
    public void decrementStock(String skuId, int qty) {
        jdbc.update("UPDATE sku SET stock = stock - ? WHERE sku_id = ?", qty, skuId);
    }

    public Optional<Sku> findSku(String skuId) {
        return jdbc.query("SELECT sku_id, style_id, size, colour, stock FROM sku WHERE sku_id = ?",
                CatalogRepository::mapSku, skuId).stream().findFirst();
    }

    /** SKUs with the commercial data of their style, for pricing a cart. */
    public Map<String, SellableSku> findSellable(Collection<String> skuIds) {
        if (skuIds.isEmpty()) {
            return Map.of();
        }
        Map<String, SellableSku> out = new HashMap<>();
        named.query("""
                SELECT k.sku_id, k.style_id, k.size, k.colour, s.brand, s.category, s.mrp_paise, s.price_paise
                FROM sku k JOIN style s ON s.id = k.style_id
                WHERE k.sku_id IN (:ids) AND NOT s.deleted""", new MapSqlParameterSource("ids", skuIds), rs -> {
            out.put(rs.getString(1), new SellableSku(rs.getString(1), rs.getLong(2), rs.getString(3), rs.getString(4),
                    rs.getString(5), rs.getString(6), rs.getLong(7), rs.getLong(8)));
        });
        return out;
    }

    public Checksum checksum() {
        return jdbc.queryForObject(
                "SELECT count(*), coalesce(sum(version), 0) FROM style WHERE NOT deleted",
                (rs, i) -> new Checksum(rs.getLong(1), rs.getLong(2)));
    }

    public Map<Long, long[]> versionsAndPrices(Collection<Long> ids) {
        Map<Long, long[]> out = new LinkedHashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        named.query("SELECT id, version, price_paise FROM style WHERE id IN (:ids) AND NOT deleted",
                new MapSqlParameterSource("ids", ids),
                rs -> {
                    out.put(rs.getLong(1), new long[] {rs.getLong(2), rs.getLong(3)});
                });
        return out;
    }

    public List<Long> sampleIds(int n) {
        return jdbc.queryForList("SELECT id FROM style WHERE NOT deleted ORDER BY id LIMIT ?", Long.class, n);
    }

    private Style mapStyle(ResultSet rs, int i) throws SQLException {
        return new Style(rs.getLong("id"), rs.getString("name"), rs.getString("brand"), rs.getString("category"),
                rs.getString("gender"), rs.getString("description"), rs.getLong("mrp_paise"),
                rs.getLong("price_paise"), fromJson(rs.getString("attributes")), rs.getInt("popularity"),
                rs.getLong("version"), rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(), new ArrayList<>());
    }

    private static Sku mapSku(ResultSet rs, int i) throws SQLException {
        return new Sku(rs.getString(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getInt(5));
    }

    private String toJson(Map<String, String> attributes) {
        try {
            return json.writeValueAsString(attributes == null ? Map.of() : attributes);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private Map<String, String> fromJson(String s) {
        try {
            return json.readValue(s, new TypeReference<LinkedHashMap<String, String>>() { });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    public record Checksum(long styles, long versionSum) {
    }

    public record SellableSku(String skuId, long styleId, String size, String colour, String brand, String category,
                              long mrpPaise, long pricePaise) {
    }
}
