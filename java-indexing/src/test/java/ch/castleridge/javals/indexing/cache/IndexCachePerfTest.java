/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.cache;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import ch.castleridge.javals.indexing.FileIndexerRegistry;
import ch.castleridge.javals.indexing.index.InMemoryIndex;
import ch.castleridge.javals.indexing.scan.InputSource;
import ch.castleridge.javals.indexing.scan.JarInput;
import ch.castleridge.javals.indexing.scan.Scanner;
import ch.castleridge.javals.indexing.scan.SourceFingerprint;

/**
 * Micro-benchmark for cache miss/hit/write. Prints timings; asserts only
 * that optimized hit stays faster than a fresh scan.
 */
class IndexCachePerfTest {

    private static final int CLASS_COUNT = 2_000;
    private static final int WARMUP = 1;
    private static final int ITERS = 3;

    @TempDir
    Path temp;

    @Test
    void measureScanMissHitAndWrite() throws Exception {
        Path jar = temp.resolve("bench.jar");
        writeManyClasses(jar, CLASS_COUNT);
        JarInput input = new JarInput(jar);
        CacheKey key = CacheKey.dep("bench:lib:1.0");
        Map<String, CacheKey> keys = Map.of(input.sourceUri(), key);

        // Warmup scan (no cache)
        for (int i = 0; i < WARMUP; i++) {
            new Scanner(FileIndexerRegistry.defaults()).scan(List.of(input), new InMemoryIndex());
        }

        long noCacheMs = avgMs(ITERS, () -> {
            new Scanner(FileIndexerRegistry.defaults()).scan(List.of(input), new InMemoryIndex());
        });

        IndexCachePaths paths = new IndexCachePaths(temp.resolve("cache"));
        long missWithLiveWriteMs;
        try (IndexCache cache = new IndexCache(paths, msg -> {})) {
            // First miss populates cache (writer runs concurrently with nothing else here)
            new Scanner(FileIndexerRegistry.defaults()).withIndexCache(cache, keys)
                    .scan(List.of(input), new InMemoryIndex());
            cache.awaitIdle(60_000);

            missWithLiveWriteMs = avgMs(ITERS, () -> {
                // Delete cache each time so this is a miss; writer competes with nothing
                // after scan in this microbench — contention is measured separately.
                Files.deleteIfExists(paths.resolve(key));
                new Scanner(FileIndexerRegistry.defaults()).withIndexCache(cache, keys)
                        .scan(List.of(input), new InMemoryIndex());
                cache.awaitIdle(60_000);
            });

            long hitMs = avgMs(ITERS, () -> {
                new Scanner(FileIndexerRegistry.defaults()).withIndexCache(cache, keys)
                        .scan(List.of(input), new InMemoryIndex());
            });

            InMemoryIndex seeded = new InMemoryIndex();
            new Scanner(FileIndexerRegistry.defaults()).scan(List.of(input), seeded);
            SourceFingerprint fp = SourceFingerprint.of(input);
            long writeOnlyMs = avgMs(ITERS, () -> {
                IndexCacheFormat.writeFile(temp.resolve("write-only.jix"), key, fp, seeded);
            });

            long loadOnlyMs = avgMs(ITERS, () -> {
                IndexCacheFormat.readFile(paths.resolve(key), input.sourceUri(),
                        seeded.identifierKind());
            });

            System.out.printf(java.util.Locale.ROOT,
                    "IndexCachePerf classes=%d noCache=%dms miss+write=%dms hit=%dms writeOnly=%dms loadOnly=%dms%n",
                    CLASS_COUNT, noCacheMs, missWithLiveWriteMs, hitMs, writeOnlyMs, loadOnlyMs);

            // Hit must beat a full scan; keep a loose bound so CI noise doesn't flake.
            assertTrue(hitMs < noCacheMs * 0.85,
                    () -> "hit " + hitMs + "ms not enough faster than scan " + noCacheMs + "ms");
        }
    }

    @Test
    void measureWriterContentionDuringParallelScan() throws Exception {
        // Several jars scanned in parallel while a prior write queue is flooded —
        // approximates cold indexing with live async writes.
        List<InputSource> jars = new ArrayList<>();
        for (int j = 0; j < 8; j++) {
            Path jar = temp.resolve("p" + j + ".jar");
            writeManyClasses(jar, 500);
            jars.add(new JarInput(jar));
        }

        long baseline = avgMs(ITERS, () ->
                new Scanner(FileIndexerRegistry.defaults()).scan(jars, new InMemoryIndex()));

        IndexCachePaths paths = new IndexCachePaths(temp.resolve("cache-c"));
        Map<String, CacheKey> keys = new java.util.LinkedHashMap<>();
        for (int j = 0; j < jars.size(); j++) {
            keys.put(jars.get(j).sourceUri(), CacheKey.dep("bench:p" + j + ":1.0"));
        }

        long withCacheMiss;
        try (IndexCache cache = new IndexCache(paths, msg -> {})) {
            withCacheMiss = avgMs(ITERS, () -> {
                for (CacheKey k : keys.values()) {
                    Files.deleteIfExists(paths.resolve(k));
                }
                new Scanner(FileIndexerRegistry.defaults()).withIndexCache(cache, keys)
                        .scan(jars, new InMemoryIndex());
                // Do NOT awaitIdle — measures wall clock of scan with writer competing
            });
            cache.awaitIdle(120_000);
        }

        System.out.printf(java.util.Locale.ROOT,
                "IndexCacheContention jars=8x500 baseline=%dms missParallel=%dms overhead=%.1f%%%n",
                baseline, withCacheMiss, 100.0 * (withCacheMiss - baseline) / Math.max(1, baseline));

        // Record overhead for humans; no hard fail — improvements tracked via print + hit test.
        assertTrue(withCacheMiss > 0);
    }

    private static long avgMs(int iters, ThrowingRunnable body) throws Exception {
        AtomicLong sum = new AtomicLong();
        for (int i = 0; i < iters; i++) {
            long t0 = System.nanoTime();
            body.run();
            sum.addAndGet((System.nanoTime() - t0) / 1_000_000L);
        }
        return sum.get() / iters;
    }

    private static void writeManyClasses(Path jar, int count) throws Exception {
        try (OutputStream out = Files.newOutputStream(jar);
             JarOutputStream jos = new JarOutputStream(out)) {
            for (int i = 0; i < count; i++) {
                String name = "bench/C" + i;
                ClassWriter cw = new ClassWriter(0);
                cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
                cw.visitEnd();
                jos.putNextEntry(new JarEntry(name + ".class"));
                jos.write(cw.toByteArray());
                jos.closeEntry();
            }
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
