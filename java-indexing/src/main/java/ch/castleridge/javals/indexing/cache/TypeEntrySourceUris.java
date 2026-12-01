/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.cache;

import ch.castleridge.javals.indexing.model.ClassFileTypeEntry;
import ch.castleridge.javals.indexing.model.SourceTypeEntry;
import ch.castleridge.javals.indexing.model.TypeEntry;

/** Rewrites {@link TypeEntry#sourceUri()} for cache load into a live classpath. */
final class TypeEntrySourceUris {

    private TypeEntrySourceUris() {}

    static TypeEntry withSourceUri(TypeEntry entry, String sourceUri) {
        if (entry == null) return null;
        if (sourceUri == null || sourceUri.equals(entry.sourceUri())) {
            return entry;
        }
        return switch (entry) {
            case SourceTypeEntry s -> new SourceTypeEntry(
                    s.resourcePath(), sourceUri, s.jvmOwnerName(), s.modifiers(), s.declKind(),
                    s.superRef(), s.interfaceRefs(), s.typeParams(), s.fields(), s.methods(),
                    s.innerTypeJvmNames(), s.permittedSubclasses(), s.recordComponents(),
                    s.annotations(), s.hints());
            case ClassFileTypeEntry c -> new ClassFileTypeEntry(
                    c.resourcePath(), sourceUri, c.jvmOwnerName(), c.modifiers(),
                    c.superRef(), c.interfaceRefs(), c.typeParams(), c.fields(), c.methods(),
                    c.innerTypeJvmNames(), c.permittedSubclasses(), c.recordComponents(),
                    c.annotations());
        };
    }
}
