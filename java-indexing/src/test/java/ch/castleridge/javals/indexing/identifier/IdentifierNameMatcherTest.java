/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.identifier;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class IdentifierNameMatcherTest {

    @Test
    void blankQueryMatchesEverything() {
        assertTrue(IdentifierNameMatcher.matches(null, "ArrayList"));
        assertTrue(IdentifierNameMatcher.matches("", "ArrayList"));
        assertTrue(IdentifierNameMatcher.matches("   ", "ArrayList"));
        assertFalse(IdentifierNameMatcher.matches("", null));
    }

    @Test
    void substringIsCaseInsensitive() {
        assertTrue(IdentifierNameMatcher.matches("list", "ArrayList"));
        assertTrue(IdentifierNameMatcher.matches("array", "ArrayList"));
        assertTrue(IdentifierNameMatcher.matches("ArrayList", "ArrayList"));
        assertTrue(IdentifierNameMatcher.matches("ARRAYLIST", "ArrayList"));
        assertFalse(IdentifierNameMatcher.matches("xyz", "ArrayList"));
    }

    @Test
    void camelHumpMatchesUppercaseQuery() {
        assertTrue(IdentifierNameMatcher.matches("AL", "ArrayList"));
        assertTrue(IdentifierNameMatcher.matches("ALi", "ArrayList"));
        assertTrue(IdentifierNameMatcher.matches("ArLi", "ArrayList"));
        assertTrue(IdentifierNameMatcher.matches("HTML", "HTMLEditor"));
        assertFalse(IdentifierNameMatcher.matches("AL", "HashMap"));
        assertFalse(IdentifierNameMatcher.matches("HE", "HTMLEditor"));
    }

    @Test
    void lowercaseOnlyDoesNotUseCamelHump() {
        // "al" is not a substring of ArrayList and has no uppercase → no match
        assertFalse(IdentifierNameMatcher.matches("al", "ArrayList"));
    }
}
