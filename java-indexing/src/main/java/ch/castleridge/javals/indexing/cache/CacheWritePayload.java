/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.cache;

import java.util.List;

import ch.castleridge.javals.indexing.identifier.IdentifierIndex;
import ch.castleridge.javals.indexing.identifier.IdentifierIndexKind;
import ch.castleridge.javals.indexing.index.InMemoryIndex;
import ch.castleridge.javals.indexing.model.ModuleEntry;

/**
 * Compact, GC-friendly snapshot of a per-source index for async cache writes.
 *
 * <p>Captures blob references and a copied identifier index so the temporary
 * {@link InMemoryIndex} (and its secondary maps) can be dropped while the
 * scan continues — avoiding retained heap that slows cold indexing.
 */
public record CacheWritePayload(
        IdentifierIndexKind identifierKind,
        byte[][] processTypeBlobs,
        List<ModuleEntry> modules,
        IdentifierIndex identifiers) {

    public static CacheWritePayload capture(InMemoryIndex index) {
        if (index == null) {
            throw new IllegalArgumentException("index");
        }
        return new CacheWritePayload(
                index.identifierKind(),
                index.snapshotTypeStore().blobs(),
                List.copyOf(index.allModules()),
                index.identifierIndex().copy());
    }
}
