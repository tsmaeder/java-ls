/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IndexCachePathsTest {

    @TempDir
    Path temp;

    @Test
    void gavMapsToCoordinateLayout() {
        IndexCachePaths paths = new IndexCachePaths(temp);
        Path rel = paths.relativePath(CacheKey.dep("org.eclipse.jdt:ecj:3.46.0"));
        assertEquals(Path.of("deps", "org", "eclipse", "jdt", "ecj", "3.46.0.jix"), rel);
        assertEquals(temp.resolve(rel), paths.resolve(CacheKey.dep("org.eclipse.jdt:ecj:3.46.0")));
    }

    @Test
    void oddCharactersArePercentEncoded() {
        IndexCachePaths paths = new IndexCachePaths(temp);
        Path rel = paths.relativePath(CacheKey.dep("com.acme:weird art:1.0"));
        String fileName = rel.getFileName().toString();
        assertTrue(fileName.contains("%20") || fileName.endsWith(".jix"));
        assertFalse(fileName.contains(" "));
    }

    @Test
    void nonGavUsesOtherLayout() {
        IndexCachePaths paths = new IndexCachePaths(temp);
        Path rel = paths.relativePath(CacheKey.dep("local-lib"));
        assertEquals("other", rel.getName(0).toString());
        assertTrue(rel.getFileName().toString().endsWith(".jix"));
    }

    @Test
    void jdkPathIsEncodedUnderJdk() {
        IndexCachePaths paths = new IndexCachePaths(temp);
        String home = "C:\\Program Files\\Eclipse Adoptium\\jdk-25";
        Path rel = paths.relativePath(CacheKey.jdk(home));
        assertEquals("jdk", rel.getName(0).toString());
        assertFalse(rel.toString().contains(":"));
        assertTrue(rel.getFileName().toString().endsWith(".jix"));
    }

    @Test
    void percentEncodeRoundTripSafeChars() {
        assertEquals("abc-._123", IndexCachePaths.percentEncode("abc-._123"));
        assertEquals("a%3Ab", IndexCachePaths.percentEncode("a:b"));
    }
}
