/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.cache;

import java.util.Objects;

/**
 * Logical identity for a cached external index slice (dependency jar or JDK).
 *
 * <p>{@link #id()} is the dep-module id for jars, or the normalized absolute
 * {@code java.home} path for JDK inputs. Layout under the cache root is
 * derived from {@link #kind()} and {@link #id()} via {@link IndexCachePaths}.
 */
public record CacheKey(Kind kind, String id) {

    public enum Kind {
        DEP,
        JDK
    }

    public CacheKey {
        Objects.requireNonNull(kind, "kind");
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("id must be non-blank");
        }
        id = id.trim();
    }

    public static CacheKey dep(String dependencyModuleId) {
        return new CacheKey(Kind.DEP, dependencyModuleId);
    }

    public static CacheKey jdk(String normalizedJavaHome) {
        return new CacheKey(Kind.JDK, normalizedJavaHome);
    }
}
