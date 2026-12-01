/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import ch.castleridge.javals.indexing.identifier.IdentifierIndexKind;
import ch.castleridge.javals.indexing.identifier.IdentifierResource;
import ch.castleridge.javals.indexing.index.InMemoryIndex;
import ch.castleridge.javals.indexing.model.ClassFileTypeEntry;
import ch.castleridge.javals.indexing.model.EmptyArrays;
import ch.castleridge.javals.indexing.model.TypeEntry;
import ch.castleridge.javals.indexing.model.TypeRef;
import ch.castleridge.javals.indexing.scan.SourceFingerprint;

class IndexCacheFormatTest {

    @TempDir
    Path temp;

    @Test
    void roundTripRewritesSourceUriAndRestoresBloom() throws Exception {
        String storedUri = "jar:file:///old/repo/lib.jar!/";
        String liveUri = "jar:file:///new/repo/lib.jar!/";
        InMemoryIndex original = new InMemoryIndex(IdentifierIndexKind.BLOOM);
        original.add(type(storedUri, "com/example/Lib.class", "com/example/Lib"));
        original.registerIdentifiers(storedUri, "com/example/Lib.class", List.of("Lib", "helper"));

        CacheKey key = CacheKey.dep("com.example:lib:1.0");
        SourceFingerprint fp = new SourceFingerprint(42L, 1000L);
        Path file = temp.resolve("lib.jix");
        IndexCacheFormat.writeFile(file, key, fp, original);

        IndexCacheFormat.Header header = IndexCacheFormat.peekHeader(file);
        assertNotNull(header);
        assertEquals(key.id(), header.logicalId());
        assertEquals(fp, header.fingerprint());
        assertEquals(IdentifierIndexKind.BLOOM, header.identifierKind());

        InMemoryIndex loaded = IndexCacheFormat.readFile(file, liveUri, IdentifierIndexKind.BLOOM);
        List<TypeEntry> types = List.copyOf(loaded.getAll("com/example/Lib"));
        assertEquals(1, types.size());
        assertEquals(liveUri, types.get(0).sourceUri());
        assertTrue(types.get(0) instanceof ClassFileTypeEntry cfe
                && "com/example/Lib.class".equals(cfe.resourcePath()));

        List<IdentifierResource> hits = loaded.resourcesContaining("Lib");
        assertFalse(hits.isEmpty());
        assertEquals(liveUri, hits.get(0).sourceUri());
        assertEquals("com/example/Lib.class", hits.get(0).resourcePath());
    }

    @Test
    void fingerprintMismatchIsDetectableFromHeader() throws Exception {
        InMemoryIndex original = new InMemoryIndex();
        original.add(type("jar:file:///x.jar!/", "A.class", "A"));
        Path file = temp.resolve("a.jix");
        IndexCacheFormat.writeFile(file, CacheKey.dep("g:a:1"), new SourceFingerprint(1, 2), original);

        IndexCacheFormat.Header header = IndexCacheFormat.peekHeader(file);
        assertNotNull(header);
        assertFalse(header.fingerprint().equals(new SourceFingerprint(1, 3)));
        assertTrue(header.fingerprint().equals(new SourceFingerprint(1, 2)));
    }

    @Test
    void dirInputStyleIndexStillRoundTripsTypes() throws Exception {
        // Sanity: format does not care about InputSource kind; DirInput is
        // simply never written by Scanner.
        InMemoryIndex original = new InMemoryIndex();
        original.add(type("file:///ws/src/", "Pkg.java", "Pkg"));
        Path file = temp.resolve("dir.jix");
        IndexCacheFormat.writeFile(file, CacheKey.dep("other:mod:1"), new SourceFingerprint(9, 9), original);
        assertTrue(Files.size(file) > 32);
        InMemoryIndex loaded = IndexCacheFormat.readFile(file, "file:///other/", IdentifierIndexKind.BLOOM);
        assertEquals("file:///other/", loaded.getAll("Pkg").iterator().next().sourceUri());
    }

    private static ClassFileTypeEntry type(String sourceUri, String resourcePath, String jvm) {
        return new ClassFileTypeEntry(
                resourcePath, sourceUri, jvm, 0x0001,
                TypeRef.resolved("java/lang/Object"),
                EmptyArrays.TYPE,
                EmptyArrays.TYPE_PARAM,
                EmptyArrays.FIELD,
                EmptyArrays.METHOD,
                EmptyArrays.STRING,
                EmptyArrays.TYPE_REF,
                EmptyArrays.RECORD_COMPONENT,
                EmptyArrays.ANNOTATION_REF);
    }
}
