package io.github.yasaswinivardhireddy.drape.pdp;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Collapses concurrent loads of the same key inside one process: the first caller runs the loader, callers
 * arriving while it runs wait for and share its result. (Across processes the Redis lock does the same.)
 */
public final class SingleFlight<K, V> {

    private final ConcurrentHashMap<K, CompletableFuture<V>> inFlight = new ConcurrentHashMap<>();

    public Result<V> run(K key, Supplier<V> loader) {
        CompletableFuture<V> mine = new CompletableFuture<>();
        CompletableFuture<V> existing = inFlight.putIfAbsent(key, mine);
        if (existing != null) {
            return new Result<>(join(existing), true);
        }
        try {
            V v = loader.get();
            mine.complete(v);
            return new Result<>(v, false);
        } catch (RuntimeException e) {
            mine.completeExceptionally(e);
            throw e;
        } finally {
            inFlight.remove(key, mine);
        }
    }

    public int inFlight() {
        return inFlight.size();
    }

    private static <V> V join(CompletableFuture<V> f) {
        try {
            return f.join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException re) {
                throw re;
            }
            throw e;
        }
    }

    /** @param shared true if this caller reused another caller's load */
    public record Result<V>(V value, boolean shared) {
    }
}
