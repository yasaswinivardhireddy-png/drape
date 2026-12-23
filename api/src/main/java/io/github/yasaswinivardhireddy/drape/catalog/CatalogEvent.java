package io.github.yasaswinivardhireddy.drape.catalog;

import java.time.Instant;

/**
 * A state-transfer event: every change carries the full style at {@code version}, so a consumer can apply
 * events idempotently and discard any event older than what it already has.
 */
public record CatalogEvent(String eventId, Type type, long styleId, long version, Instant occurredAt, Style style) {

    public enum Type { STYLE_UPSERTED, STYLE_DELETED }
}
