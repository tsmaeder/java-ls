/**
 * Copyright 2026 by Anysphere Inc.
 * 
 * Licensed under the MIT License.
 * 
 * SPDX-License-Identifier: MIT
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.source.javac;

import org.junit.jupiter.api.Test;

import ch.castleridge.javals.indexing.index.Index;
import ch.castleridge.javals.indexing.index.InMemoryIndex;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SourceIndexerBloomTest {

    private static final String RESOURCE_URI = "mem:///Refs.java";
    private static final String SOURCE_URI = "index:///source/";

    @Test
    void registersIdentifiersWithDeclaredAndReferencedNames() {
        Index index = new InMemoryIndex();
        JavacSourceIndexer.index(RESOURCE_URI, SOURCE_URI, """
                package p;

                import java.util.List;
                class Refs {
                    int count;
                    void use(List<String> items) {
                        count = items.size();
                    }
                }
                """, index);

        assertTrue(contains(index, "Refs"));
        assertTrue(contains(index, "count"));
        assertTrue(contains(index, "use"));
        assertTrue(contains(index, "List"));
        assertTrue(contains(index, "items"));
        assertTrue(contains(index, "size"));
        assertFalse(contains(index, "definitelyNotInThisFile"));
    }

    private static boolean contains(Index index, String name) {
        return index.resourcesContaining(name).stream().anyMatch(r ->
                RESOURCE_URI.equals(r.resourceUri()) || RESOURCE_URI.equals(r.resourcePath()));
    }
}
