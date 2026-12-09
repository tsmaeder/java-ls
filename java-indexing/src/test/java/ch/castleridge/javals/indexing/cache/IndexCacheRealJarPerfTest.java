/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.cache;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import ch.castleridge.javals.indexing.FileIndexerRegistry;
import ch.castleridge.javals.indexing.index.InMemoryIndex;
import ch.castleridge.javals.indexing.scan.InputSource;
import ch.castleridge.javals.indexing.scan.JarInput;
import ch.castleridge.javals.indexing.scan.JrtInput;
import ch.castleridge.javals.indexing.scan.Scanner;
import ch.castleridge.javals.indexing.scan.SourceFingerprint;

/**
 * Realistic timings against Guava / JDK from the local machine. Prints timings;
 * asserts only that a warmed cache hit stays faster than a fresh scan (skipped
 * when local disk I/O is too slow for the comparison to be meaningful).
 */
class IndexCacheRealJarPerfTest {

    private static final int WARMUP = 1;
    private static final int ITERS = 3;

    @TempDir
    Path temp;

    @Test
    void guavaScanVsHitVsWrite() throws Exception {
        Path guava = Path.of(System.getProperty("user.home"),
                ".m2/repository/com/google/guava/guava/32.1.1-jre/guava-32.1.1-jre.jar");
        assumeTrue(Files.isRegularFile(guava), "guava jar not in local m2");

        JarInput input = new JarInput(guava);
        CacheKey key = CacheKey.dep("com.google.guava:guava:32.1.1-jre");
        Map<String, CacheKey> keys = Map.of(input.sourceUri(), key);
        IndexCachePaths paths = new IndexCachePaths(temp.resolve("cache"));

        for (int i = 0; i < WARMUP; i++) {
            new Scanner(FileIndexerRegistry.defaults()).scan(List.of(input), new InMemoryIndex());
        }

        long noCache = avgMs(ITERS, () ->
                new Scanner(FileIndexerRegistry.defaults()).scan(List.of(input), new InMemoryIndex()));

        try (IndexCache cache = new IndexCache(paths, msg -> {})) {
            long miss = time(() -> {
                new Scanner(FileIndexerRegistry.defaults()).withIndexCache(cache, keys)
                        .scan(List.of(input), new InMemoryIndex());
            });
            cache.awaitIdle(180_000);

            // Warm the hit path / OS page cache before measuring.
            new Scanner(FileIndexerRegistry.defaults()).withIndexCache(cache, keys)
                    .scan(List.of(input), new InMemoryIndex());

            long hit = avgMs(ITERS, () ->
                    new Scanner(FileIndexerRegistry.defaults()).withIndexCache(cache, keys)
                            .scan(List.of(input), new InMemoryIndex()));

            InMemoryIndex seeded = new InMemoryIndex();
            new Scanner(FileIndexerRegistry.defaults()).scan(List.of(input), seeded);
            SourceFingerprint fp = SourceFingerprint.of(input);
            long writeOnly = avgMs(ITERS, () ->
                    IndexCacheFormat.writeFile(temp.resolve("g.jix"), key, fp, seeded));
            long loadOnly = avgMs(ITERS, () ->
                    IndexCacheFormat.readFile(paths.resolve(key), input.sourceUri(), seeded.identifierKind()));

            System.out.printf(java.util.Locale.ROOT,
                    "GuavaPerf types=%d noCache=%dms miss=%dms hit=%dms writeOnly=%dms loadOnly=%dms hitSpeedup=%.2fx%n",
                    seeded.size(), noCache, miss, hit, writeOnly, loadOnly,
                    (double) noCache / Math.max(1, hit));

            assumeTrue(loadOnly < noCache,
                    "disk too slow for meaningful Guava cache timing (loadOnly=" + loadOnly
                            + "ms, noCache=" + noCache + "ms)");
            assertTrue(hit < noCache * 0.85,
                    () -> "hit " + hit + "ms not enough faster than scan " + noCache + "ms");
        }
    }

    @Test
    void jdkScanVsHitVsWrite() throws Exception {
        Path javaHome = Path.of(System.getProperty("java.home"));
        JrtInput input = new JrtInput(javaHome);
        CacheKey key = CacheKey.jdk(javaHome.toAbsolutePath().normalize().toString());
        Map<String, CacheKey> keys = Map.of(input.sourceUri(), key);
        IndexCachePaths paths = new IndexCachePaths(temp.resolve("cache-jdk"));

        System.out.println("JDK warmup scan…");
        for (int i = 0; i < WARMUP; i++) {
            new Scanner(FileIndexerRegistry.defaults()).scan(List.of((InputSource) input), new InMemoryIndex());
        }

        long noCache = avgMs(ITERS, () ->
                new Scanner(FileIndexerRegistry.defaults()).scan(List.of((InputSource) input), new InMemoryIndex()));

        try (IndexCache cache = new IndexCache(paths, msg -> {})) {
            long miss = time(() ->
                    new Scanner(FileIndexerRegistry.defaults()).withIndexCache(cache, keys)
                            .scan(List.of((InputSource) input), new InMemoryIndex()));
            cache.awaitIdle(300_000);

            // Warm the hit path / OS page cache before measuring.
            new Scanner(FileIndexerRegistry.defaults()).withIndexCache(cache, keys)
                    .scan(List.of((InputSource) input), new InMemoryIndex());

            long hit = avgMs(ITERS, () ->
                    new Scanner(FileIndexerRegistry.defaults()).withIndexCache(cache, keys)
                            .scan(List.of((InputSource) input), new InMemoryIndex()));

            InMemoryIndex seeded = new InMemoryIndex();
            new Scanner(FileIndexerRegistry.defaults()).scan(List.of((InputSource) input), seeded);
            SourceFingerprint fp = SourceFingerprint.of(input);
            long writeOnly = avgMs(ITERS, () ->
                    IndexCacheFormat.writeFile(temp.resolve("jdk.jix"), key, fp, seeded));
            long loadOnly = avgMs(ITERS, () ->
                    IndexCacheFormat.readFile(paths.resolve(key), input.sourceUri(), seeded.identifierKind()));

            System.out.printf(java.util.Locale.ROOT,
                    "JdkPerf types=%d noCache=%dms miss=%dms hit=%dms writeOnly=%dms loadOnly=%dms hitSpeedup=%.2fx%n",
                    seeded.size(), noCache, miss, hit, writeOnly, loadOnly,
                    (double) noCache / Math.max(1, hit));

            assumeTrue(loadOnly < noCache,
                    "disk too slow for meaningful JDK cache timing (loadOnly=" + loadOnly
                            + "ms, noCache=" + noCache + "ms)");
            assertTrue(hit < noCache * 0.85,
                    () -> "hit " + hit + "ms not enough faster than scan " + noCache + "ms");
        }
    }

    private static long avgMs(int iters, ThrowingRunnable body) throws Exception {
        long sum = 0L;
        for (int i = 0; i < iters; i++) {
            sum += time(body);
        }
        return sum / iters;
    }

    private static long time(ThrowingRunnable body) throws Exception {
        long t0 = System.nanoTime();
        body.run();
        return (System.nanoTime() - t0) / 1_000_000L;
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
