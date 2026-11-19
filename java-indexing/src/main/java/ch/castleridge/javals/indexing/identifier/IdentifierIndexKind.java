/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.identifier;

/**
 * Selects how per-resource identifier names are stored for candidate
 * lookup (find-references, subtype search).
 */
public enum IdentifierIndexKind {
    /** Per-resource bloom filters; {@code resourcesContaining} may false-positive. */
    BLOOM,
    /** Exact inverted postings from simple name to resources. */
    INVERTED;

    public static IdentifierIndexKind parse(String raw) {
        if (raw == null || raw.isBlank()) return BLOOM;
        return IdentifierIndexKind.valueOf(raw.trim().toUpperCase());
    }
}
