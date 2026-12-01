/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.cache;

import java.util.Objects;

import ch.castleridge.javals.indexing.scan.InputSource;

/**
 * An {@link InputSource} paired with an optional {@link CacheKey}.
 * Workspace directories have a null key and are never persisted.
 */
public record CacheableSource(InputSource source, CacheKey cacheKey) {

    public CacheableSource {
        Objects.requireNonNull(source, "source");
    }

    public static CacheableSource uncached(InputSource source) {
        return new CacheableSource(source, null);
    }

    public static CacheableSource of(InputSource source, CacheKey key) {
        return new CacheableSource(source, key);
    }

    public boolean cacheable() {
        return cacheKey != null;
    }
}
