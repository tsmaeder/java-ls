/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.identifier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import ch.castleridge.javals.indexing.index.Index;
import ch.castleridge.javals.indexing.index.InMemoryIndex;

class IdentifierIndexTest {

    @ParameterizedTest
    @EnumSource(IdentifierIndexKind.class)
    void resourcesContainingFindsRegisteredNames(IdentifierIndexKind kind) {
        InMemoryIndex index = new InMemoryIndex(kind);
        index.registerIdentifiers("file:///a/", "p/A.java", List.of("Foo", "bar"));
        index.registerIdentifiers("file:///b/", "p/B.java", List.of("Foo", "baz"));

        assertEquals(2, index.resourcesContaining("Foo").size());
        assertEquals(1, index.resourcesContaining("bar").size());
        assertEquals("p/A.java", index.resourcesContaining("bar").get(0).resourcePath());
        assertTrue(index.resourcesContaining("missing").isEmpty());
    }

    @ParameterizedTest
    @EnumSource(IdentifierIndexKind.class)
    void putResourceRemovesOldIdentifierHits(IdentifierIndexKind kind) {
        InMemoryIndex index = new InMemoryIndex(kind);
        String uri = "file:///src/";
        index.registerIdentifiers(uri, "p/A.java", List.of("Old"));

        InMemoryIndex replacement = new InMemoryIndex(kind);
        replacement.registerIdentifiers(uri, "p/A.java", List.of("New"));
        index.putResource(uri, "p/A.java", replacement);

        assertTrue(index.resourcesContaining("Old").isEmpty());
        assertFalse(index.resourcesContaining("New").isEmpty());
    }

    @ParameterizedTest
    @EnumSource(IdentifierIndexKind.class)
    void addAllMergesSameKind(IdentifierIndexKind kind) {
        InMemoryIndex source = new InMemoryIndex(kind);
        source.registerIdentifiers("file:///", "a/A.java", List.of("Shared"));

        InMemoryIndex target = new InMemoryIndex(kind);
        target.addAll(source);

        assertEquals(1, target.resourcesContaining("Shared").size());
    }

    @ParameterizedTest
    @EnumSource(IdentifierIndexKind.class)
    void newEmptyPreservesKindForTempMerge(IdentifierIndexKind kind) {
        InMemoryIndex target = new InMemoryIndex(kind);
        Index temp = target.newEmpty();
        temp.registerIdentifiers("file:///", "a/A.java", List.of("ViaTemp"));
        target.addAll(temp);
        assertEquals(1, target.resourcesContaining("ViaTemp").size());
    }

    @ParameterizedTest
    @EnumSource(IdentifierIndexKind.class)
    void resourcesMatchingSupportDependsOnKind(IdentifierIndexKind kind) {
        InMemoryIndex index = new InMemoryIndex(kind);
        index.registerIdentifiers("file:///a/", "p/ArrayList.java", List.of("ArrayList", "size"));
        index.registerIdentifiers("file:///b/", "p/HashMap.java", List.of("HashMap", "put"));

        if (kind == IdentifierIndexKind.INVERTED) {
            assertTrue(index.supportsResourcesMatching());
            assertEquals(1, index.resourcesMatching("AL", 10).size());
            assertEquals("p/ArrayList.java", index.resourcesMatching("AL", 10).get(0).resourcePath());
            assertEquals(1, index.resourcesMatching("list", 10).size());
            assertEquals(2, index.resourcesMatching("", 10).size());
            assertEquals(1, index.resourcesMatching("", 1).size());
        } else {
            assertFalse(index.supportsResourcesMatching());
            assertTrue(index.resourcesMatching("AL", 10).isEmpty());
            assertTrue(index.resourcesMatching("", 10).isEmpty());
        }
    }
}
