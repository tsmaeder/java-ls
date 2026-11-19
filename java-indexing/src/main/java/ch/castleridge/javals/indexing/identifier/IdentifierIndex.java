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

    /** Every registered resource (for export / debugging). */
    List<IdentifierResource> allResources();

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
