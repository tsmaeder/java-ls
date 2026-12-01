/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import ch.castleridge.javals.indexing.FileIndexerRegistry;
import ch.castleridge.javals.indexing.bytecode.BytecodeIndexer;
import ch.castleridge.javals.indexing.index.InMemoryIndex;
import ch.castleridge.javals.indexing.scan.JarInput;
import ch.castleridge.javals.indexing.scan.Scanner;
import ch.castleridge.javals.indexing.scan.SourceFingerprint;
import ch.castleridge.javals.indexing.source.SourceIndexer;

class IndexCacheScannerTest {

    @TempDir
    Path temp;

    @Test
    void missScansThenHitSkipsRescan() throws Exception {
        Path jar = temp.resolve("demo.jar");
        writeClassJar(jar, "demo/Hello");

        IndexCachePaths paths = new IndexCachePaths(temp.resolve("cache"));
        try (IndexCache cache = new IndexCache(paths, msg -> {})) {
            CacheKey key = CacheKey.dep("demo:hello:1.0");
            JarInput input = new JarInput(jar);
            Map<String, CacheKey> keys = Map.of(input.sourceUri(), key);

            AtomicInteger indexCalls = new AtomicInteger();
            FileIndexerRegistry counting = FileIndexerRegistry.of(
                    SourceIndexer.javac(), countingBytecode(indexCalls));

            InMemoryIndex first = new InMemoryIndex();
            new Scanner(counting).withIndexCache(cache, keys).scan(List.of(input), first);
            assertTrue(indexCalls.get() > 0);
            assertEquals(1, first.getAll("demo/Hello").size());
            cache.awaitIdle(5_000);

            Path cached = paths.resolve(key);
            assertTrue(Files.isRegularFile(cached));

            int afterMiss = indexCalls.get();
            InMemoryIndex second = new InMemoryIndex();
            new Scanner(counting).withIndexCache(cache, keys).scan(List.of(input), second);
            assertEquals(afterMiss, indexCalls.get(), "cache hit must not re-index class files");
            assertEquals(1, second.getAll("demo/Hello").size());
            assertEquals(input.sourceUri(), second.getAll("demo/Hello").iterator().next().sourceUri());
        }
    }

    @Test
    void fingerprintChangeForcesMiss() throws Exception {
        Path jar = temp.resolve("demo.jar");
        writeClassJar(jar, "demo/Hello");

        IndexCachePaths paths = new IndexCachePaths(temp.resolve("cache"));
        try (IndexCache cache = new IndexCache(paths, msg -> {})) {
            CacheKey key = CacheKey.dep("demo:hello:1.0");
            JarInput input = new JarInput(jar);
            Map<String, CacheKey> keys = Map.of(input.sourceUri(), key);

            InMemoryIndex first = new InMemoryIndex();
            new Scanner(FileIndexerRegistry.defaults()).withIndexCache(cache, keys)
                    .scan(List.of(input), first);
            cache.awaitIdle(5_000);

            SourceFingerprint live = SourceFingerprint.of(input);
            assertTrue(live != null);
            IndexCacheFormat.Header header = IndexCacheFormat.peekHeader(paths.resolve(key));
            assertTrue(header != null);
            assertEquals(live, header.fingerprint());

            Thread.sleep(50);
            writeClassJar(jar, "demo/Hello2");
            AtomicInteger indexCalls = new AtomicInteger();
            InMemoryIndex second = new InMemoryIndex();
            new Scanner(FileIndexerRegistry.of(SourceIndexer.javac(), countingBytecode(indexCalls)))
                    .withIndexCache(cache, keys)
                    .scan(List.of(new JarInput(jar)), second);
            assertTrue(indexCalls.get() > 0, "changed jar must miss cache and rescan");
            assertEquals(1, second.getAll("demo/Hello2").size());
        }
    }

    private static BytecodeIndexer countingBytecode(AtomicInteger counter) {
        BytecodeIndexer delegate = BytecodeIndexer.asm();
        return (resourcePath, sourceUri, bytes, into) -> {
            counter.incrementAndGet();
            delegate.index(resourcePath, sourceUri, bytes, into);
        };
    }

    private static void writeClassJar(Path jar, String jvmName) throws Exception {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, jvmName, null, "java/lang/Object", null);
        cw.visitEnd();
        byte[] classBytes = cw.toByteArray();
        try (OutputStream out = Files.newOutputStream(jar);
             JarOutputStream jos = new JarOutputStream(out)) {
            jos.putNextEntry(new JarEntry(jvmName + ".class"));
            jos.write(classBytes);
            jos.closeEntry();
        }
    }
}
