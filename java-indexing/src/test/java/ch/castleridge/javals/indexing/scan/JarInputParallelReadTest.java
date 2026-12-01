/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.scan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ForkJoinPool;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import ch.castleridge.javals.indexing.FileIndexerRegistry;
import ch.castleridge.javals.indexing.index.InMemoryIndex;

/**
 * Verifies deferred jar inflation: concurrent BytesProvider reads against one
 * open JarFile match a single-thread baseline and do not fail under load.
 */
class JarInputParallelReadTest {

    private static final int CLASS_COUNT = 512;

    @TempDir
    Path temp;

    @Test
    void concurrentScanMatchesSerialBaseline() throws Exception {
        Path jar = temp.resolve("parallel.jar");
        writeDeflatedClasses(jar, CLASS_COUNT);

        InMemoryIndex serial = new InMemoryIndex();
        List<Throwable> serialFailures;
        try (ForkJoinPool one = new ForkJoinPool(1)) {
            serialFailures = new Scanner(one, FileIndexerRegistry.defaults())
                    .scan(List.of(new JarInput(jar)), serial)
                    .failures();
        }

        InMemoryIndex parallel = new InMemoryIndex();
        List<Throwable> parallelFailures;
        try (ForkJoinPool many = new ForkJoinPool(Math.max(4, Runtime.getRuntime().availableProcessors()))) {
            parallelFailures = new Scanner(many, FileIndexerRegistry.defaults())
                    .scan(List.of(new JarInput(jar)), parallel)
                    .failures();
        }

        assertTrue(serialFailures.isEmpty(), () -> "serial failures: " + serialFailures);
        assertTrue(parallelFailures.isEmpty(), () -> "parallel failures: " + parallelFailures);
        assertEquals(serial.size(), parallel.size());
        assertEquals(serial.entryCount(), parallel.entryCount());
        assertEquals(CLASS_COUNT, serial.size());
    }

    @Test
    void readEntryConcurrentlyAgainstSharedJarFile() throws Exception {
        Path jar = temp.resolve("shared.jar");
        writeDeflatedClasses(jar, CLASS_COUNT);

        List<String> names = new ArrayList<>();
        try (JarFile jf = new JarFile(jar.toFile())) {
            jf.stream()
                    .filter(e -> !e.isDirectory() && e.getName().endsWith(".class"))
                    .forEach(e -> names.add(e.getName()));
        }
        assertEquals(CLASS_COUNT, names.size());

        try (JarFile jf = new JarFile(jar.toFile());
             ForkJoinPool pool = new ForkJoinPool(Math.max(4, Runtime.getRuntime().availableProcessors()))) {
            List<byte[]> bytes = pool.submit(() -> names.parallelStream().map(name -> {
                try {
                    return JarInput.readEntry(jf, name);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }).toList()).get();

            assertEquals(CLASS_COUNT, bytes.size());
            for (byte[] b : bytes) {
                assertTrue(b.length > 0);
                // CAFEBABE
                assertEquals((byte) 0xCA, b[0]);
                assertEquals((byte) 0xFE, b[1]);
                assertEquals((byte) 0xBA, b[2]);
                assertEquals((byte) 0xBE, b[3]);
            }
        }
    }

    private static void writeDeflatedClasses(Path jar, int count) throws Exception {
        try (OutputStream out = Files.newOutputStream(jar);
             JarOutputStream jos = new JarOutputStream(out)) {
            // Default DEFLATED compression so Inflater is on the read path.
            for (int i = 0; i < count; i++) {
                String name = "p/C" + i;
                ClassWriter cw = new ClassWriter(0);
                cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
                cw.visitEnd();
                jos.putNextEntry(new JarEntry(name + ".class"));
                jos.write(cw.toByteArray());
                jos.closeEntry();
            }
        }
    }
}
