/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.cache;

import java.util.List;

import ch.castleridge.javals.indexing.identifier.IdentifierIndex;
import ch.castleridge.javals.indexing.model.ModuleEntry;

/** Decoded cache payload ready to {@code importCacheSlice} into a live index. */
record IndexCacheSlice(
        byte[][] processTypeBlobs,
        List<ModuleEntry> modules,
        IdentifierIndex identifiers) {}
