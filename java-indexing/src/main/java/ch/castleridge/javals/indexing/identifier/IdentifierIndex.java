/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.identifier;

import java.util.Collection;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * Per-{@link InMemoryIndex} store of identifier → resource candidates.
 * Not thread-safe on its own; the owning index serializes access.
 */
public interface IdentifierIndex {

    IdentifierIndexKind kind();

    void register(String sourceUri, String resourcePath, Collection<? extends CharSequence> names);

    /** @return true when anything was removed */
    boolean removeResource(String sourceUri, String resourcePath);

    /** @return true when anything was removed */
    boolean removeSource(String sourceUri);

    /**
     * Merge every registration from {@code other}. Same-kind only; callers
     * must not mix {@link IdentifierIndexKind}s.
     */
    void addAll(IdentifierIndex other);

    List<IdentifierResource> resourcesContaining(String simpleName);

    /**
     * Whether {@link #resourcesMatching(String, int)} can return useful results
     * for this backend. Bloom indexes discard names and return {@code false}.
     */
    default boolean supportsResourcesMatching() {
        return false;
    }

    /**
     * Resources that contain at least one simple name matching {@code query}
     * (substring / camel-hump; blank query matches all). Default: unsupported.
     * {@code limit <= 0} means uncapped.
     */
    default List<IdentifierResource> resourcesMatching(String query, int limit) {
        return List.of();
    }

    /** Every registered resource (for export / debugging). */
    List<IdentifierResource> allResources(int limit);

    /**
     * Export each registration's names for cross-engine merge. Bloom
     * backends that discarded names may no-op.
     */
    void forEachRegistration(BiConsumer<IdentifierResource, Collection<String>> consumer);

    boolean isEmpty();

    int resourceCount();

    /** Independent copy suitable for prepare-outside-lock then {@link #addAll}. */
    IdentifierIndex copy();

    static IdentifierIndex create(IdentifierIndexKind kind) {
        return switch (kind == null ? IdentifierIndexKind.BLOOM : kind) {
            case BLOOM -> new BloomIdentifierIndex();
            case INVERTED -> new InvertedIdentifierIndex();
        };
    }
}
