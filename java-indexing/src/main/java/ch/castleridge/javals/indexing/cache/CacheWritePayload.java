/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.cache;

import java.util.ArrayList;
import java.util.Collections;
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
 *
 * <p>When {@link #localStringTable()} is non-null, {@link #typeBlobs()} are
 * encoded against that dense id→string table. When null, blobs use the
 * process {@link ch.castleridge.javals.indexing.model.StringTable}.
 */
public record CacheWritePayload(
        IdentifierIndexKind identifierKind,
        byte[][] typeBlobs,
        List<String> localStringTable,
        List<ModuleEntry> modules,
        IdentifierIndex identifiers) {

    public static CacheWritePayload capture(InMemoryIndex index) {
        if (index == null) {
            throw new IllegalArgumentException("index");
        }
        List<String> local = index.localStrings();
        // LocalStringTable uses id 0 = null; List.copyOf rejects null elements.
        List<String> localCopy = local == null
                ? null
                : Collections.unmodifiableList(new ArrayList<>(local));
        return new CacheWritePayload(
                index.identifierKind(),
                index.snapshotTypeStore().blobs(),
                localCopy,
                List.copyOf(index.allModules()),
                index.identifierIndex().copy());
    }
}
