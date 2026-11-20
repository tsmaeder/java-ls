/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.lsp4j.SymbolInformation;
import org.eclipse.lsp4j.SymbolKind;
import org.junit.jupiter.api.Test;

import ch.castleridge.javals.analysis.javac.JavacDietSources;
import ch.castleridge.javals.ast.CompilationUnit;

class WorkspaceSymbolSupportTest {

    private static final String SOURCE = """
            package demo;

            public class ArrayList {
                void add() {}
                void size() {}
            }

            class HashMap {
                void put() {}
            }
            """;

    private static final String URI = "file:///workspace/demo/Types.java";

    @Test
    void camelHumpQuerySelectsMatchingDeclarations() {
        CompilationUnit cu = JavacDietSources.lower(URI, SOURCE);
        List<SymbolInformation> out = new ArrayList<>();
        boolean capped = WorkspaceSymbolSupport.collectMatching(cu, URI, "AL", 100, out);
        assertFalse(capped);
        assertEquals(1, out.size());
        assertEquals("ArrayList", out.get(0).getName());
        assertEquals(SymbolKind.Class, out.get(0).getKind());
        assertEquals(URI, out.get(0).getLocation().getUri());
    }

    @Test
    void blankQueryCollectsAllUntilCap() {
        CompilationUnit cu = JavacDietSources.lower(URI, SOURCE);
        List<SymbolInformation> out = new ArrayList<>();
        boolean capped = WorkspaceSymbolSupport.collectMatching(cu, URI, "", 2, out);
        assertTrue(capped);
        assertEquals(2, out.size());
    }

    @Test
    void substringMatchesNestedMembers() {
        CompilationUnit cu = JavacDietSources.lower(URI, SOURCE);
        List<SymbolInformation> out = new ArrayList<>();
        WorkspaceSymbolSupport.collectMatching(cu, URI, "add", 100, out);
        assertEquals(1, out.size());
        assertEquals("add", out.get(0).getName());
        assertEquals("ArrayList", out.get(0).getContainerName());
        assertEquals(SymbolKind.Method, out.get(0).getKind());
    }
}
