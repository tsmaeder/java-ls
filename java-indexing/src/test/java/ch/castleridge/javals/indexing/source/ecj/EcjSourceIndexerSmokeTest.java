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
package ch.castleridge.javals.indexing.source.ecj;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;

import ch.castleridge.javals.indexing.IndexTestUtils;
import ch.castleridge.javals.indexing.index.InMemoryIndex;
import ch.castleridge.javals.indexing.index.Index;
import ch.castleridge.javals.indexing.model.MethodEntry;
import ch.castleridge.javals.indexing.model.SourceTypeEntry;
import ch.castleridge.javals.indexing.model.TypeDeclKind;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EcjSourceIndexerSmokeTest {
    private static final String RESOURCE_URI = "mem:///Hello.java";
    private static final String SOURCE_URI = "index:///source/";

    @Test
    void indexesSimplePublicClass() {
        Index index = new InMemoryIndex();
        EcjSourceIndexer.index(
                RESOURCE_URI,
                SOURCE_URI,
                """
                        package p;

                        public class Hello {
                            public int value = 1;
                            public void greet() {
                                System.out.println(value);
                            }
                        }
                        """,
                index);

        SourceTypeEntry hello = (SourceTypeEntry) IndexTestUtils.get(index, "p/Hello");
        assertNotNull(hello);
        assertEquals(TypeDeclKind.CLASS, hello.declKind());
        assertTrue((hello.modifiers() & Opcodes.ACC_PUBLIC) != 0);
        assertTrue(java.util.Arrays.stream(hello.fields()).anyMatch(f -> f.name().equals("value")));
        assertTrue(java.util.Arrays.stream(hello.methods()).anyMatch(m -> m.name().equals("greet")));

        assertTrue(index.resourcesContaining("println").stream().anyMatch(r ->
                RESOURCE_URI.equals(r.resourceUri()) || RESOURCE_URI.equals(r.resourcePath())));
        assertTrue(index.resourcesContaining("value").stream().anyMatch(r ->
                RESOURCE_URI.equals(r.resourceUri()) || RESOURCE_URI.equals(r.resourcePath())));
        assertTrue(index.resourcesContaining("definitelyNotInThisFile").stream().noneMatch(r ->
                RESOURCE_URI.equals(r.resourceUri()) || RESOURCE_URI.equals(r.resourcePath())));
    }

    @Test
    void interfaceFieldStoresCompileTimeConstant() {
        Index index = new InMemoryIndex();
        EcjSourceIndexer.index(
                "mem:///Hints.java",
                SOURCE_URI,
                """
                        package p;

                        public interface Hints {
                            String HINT_FLUSH_MODE = "org.hibernate.flushMode";
                            int INSERT = 1;
                        }
                        """,
                index);

        SourceTypeEntry hints = (SourceTypeEntry) IndexTestUtils.get(index, "p/Hints");
        assertNotNull(hints);
        assertEquals(TypeDeclKind.INTERFACE, hints.declKind());

        var flush = java.util.Arrays.stream(hints.fields())
                .filter(f -> f.name().equals("HINT_FLUSH_MODE"))
                .findFirst()
                .orElseThrow();
        assertEquals("org.hibernate.flushMode", flush.constantValue());
        assertTrue((flush.modifiers() & Opcodes.ACC_PUBLIC) != 0);
        assertTrue((flush.modifiers() & Opcodes.ACC_STATIC) != 0);
        assertTrue((flush.modifiers() & Opcodes.ACC_FINAL) != 0);

        var insert = java.util.Arrays.stream(hints.fields())
                .filter(f -> f.name().equals("INSERT"))
                .findFirst()
                .orElseThrow();
        assertEquals(1, insert.constantValue());
    }

    @Test
    void varargsMethodSetsVarargsFlag() {
        Index index = new InMemoryIndex();
        EcjSourceIndexer.index(
                "mem:///V.java",
                SOURCE_URI,
                """
                        package p;

                        class V {
                            static void all(int... xs) {}
                        }
                        """,
                index);

        SourceTypeEntry v = (SourceTypeEntry) IndexTestUtils.get(index, "p/V");
        assertNotNull(v);
        MethodEntry all = java.util.Arrays.stream(v.methods())
                .filter(m -> m.name().equals("all"))
                .findFirst()
                .orElseThrow();
        assertTrue(all.varargs(), "int... should be indexed as a varargs method after parse-only ECJ indexing");
    }

    @Test
    void dietParseStillIndexesMethodBodyIdentifiers() {
        Index index = new InMemoryIndex();
        EcjSourceIndexer.index(
                RESOURCE_URI,
                SOURCE_URI,
                """
                        package p;

                        public class BodyOnly {
                            public void run() {
                                exclusivelyInBody();
                            }
                            private void exclusivelyInBody() {}
                        }
                        """,
                index);

        SourceTypeEntry type = (SourceTypeEntry) IndexTestUtils.get(index, "p/BodyOnly");
        assertNotNull(type);
        assertTrue(index.resourcesContaining("exclusivelyInBody").stream().anyMatch(r ->
                RESOURCE_URI.equals(r.resourceUri()) || RESOURCE_URI.equals(r.resourcePath())),
                "identifier used only inside a method body must still be indexed under diet parse");
    }

    @Test
    void unicodeEscapedHeaderIdentifierAndBodyIdentifierAreIndexed() {
        Index index = new InMemoryIndex();
        String resourceUri = "mem:///Escaped.java";
        EcjSourceIndexer.index(
                resourceUri,
                SOURCE_URI,
                """
                        package p;

                        public class Escaped {
                            public int \\u0076alue = 1;
                            public void run() {
                                exclusivelyInBody();
                            }
                        }
                        """,
                index);

        SourceTypeEntry type = (SourceTypeEntry) IndexTestUtils.get(index, "p/Escaped");
        assertNotNull(type);
        assertTrue(java.util.Arrays.stream(type.fields()).anyMatch(f -> f.name().equals("value")),
                "unicode-escaped header identifier must still be indexed");
        assertTrue(index.resourcesContaining("value").stream().anyMatch(r ->
                resourceUri.equals(r.resourceUri()) || resourceUri.equals(r.resourcePath())));
        assertTrue(index.resourcesContaining("exclusivelyInBody").stream().anyMatch(r ->
                resourceUri.equals(r.resourceUri()) || resourceUri.equals(r.resourcePath())),
                "identifier used only inside a method body must still be indexed");
    }

    @Test
    void moduleRestrictedNamesAfterImportsRemainIdentifiers() {
        Index index = new InMemoryIndex();
        EcjSourceIndexer.index(
                "mem:///Names.java",
                SOURCE_URI,
                """
                        package p;

                        import java.util.List;

                        public class Names {
                            public List to;
                            public int with;
                            public void open() {}
                        }
                        """,
                index);

        SourceTypeEntry type = (SourceTypeEntry) IndexTestUtils.get(index, "p/Names");
        assertNotNull(type);
        assertTrue(java.util.Arrays.stream(type.fields()).anyMatch(f -> f.name().equals("to")));
        assertTrue(java.util.Arrays.stream(type.fields()).anyMatch(f -> f.name().equals("with")));
        assertTrue(java.util.Arrays.stream(type.methods()).anyMatch(m -> m.name().equals("open")));
    }

    @Test
    void dietParseStillIndexesInitializerBodyIdentifiers() {
        Index index = new InMemoryIndex();
        String resourceUri = "mem:///InitOnly.java";
        EcjSourceIndexer.index(
                resourceUri,
                SOURCE_URI,
                """
                        package p;

                        public class InitOnly {
                            static {
                                exclusivelyInStaticInit();
                            }
                            {
                                exclusivelyInInstanceInit();
                            }
                        }
                        """,
                index);

        SourceTypeEntry type = (SourceTypeEntry) IndexTestUtils.get(index, "p/InitOnly");
        assertNotNull(type);
        assertTrue(index.resourcesContaining("exclusivelyInStaticInit").stream().anyMatch(r ->
                resourceUri.equals(r.resourceUri()) || resourceUri.equals(r.resourcePath())),
                "identifier used only inside a static initializer must still be indexed under diet parse");
        assertTrue(index.resourcesContaining("exclusivelyInInstanceInit").stream().anyMatch(r ->
                resourceUri.equals(r.resourceUri()) || resourceUri.equals(r.resourcePath())),
                "identifier used only inside an instance initializer must still be indexed under diet parse");
    }
}
