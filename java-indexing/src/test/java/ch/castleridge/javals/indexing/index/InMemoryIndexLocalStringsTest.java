/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.index;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import ch.castleridge.javals.indexing.model.ClassFileTypeEntry;
import ch.castleridge.javals.indexing.model.EmptyArrays;
import ch.castleridge.javals.indexing.model.LocalStringTable;
import ch.castleridge.javals.indexing.model.StringInterner;
import ch.castleridge.javals.indexing.model.TypeEntry;
import ch.castleridge.javals.indexing.model.TypeRef;

class InMemoryIndexLocalStringsTest {

    @Test
    void newEmptyUsesLocalStringTable() {
        InMemoryIndex root = new InMemoryIndex();
        assertSame(StringInterner.PROCESS, root.stringInterner());
        Index temp = root.newEmpty();
        assertInstanceOf(InMemoryIndex.class, temp);
        assertInstanceOf(LocalStringTable.class, ((InMemoryIndex) temp).stringInterner());
    }

    @Test
    void addAllRemapsLocalBlobsIntoProcessIndex() {
        InMemoryIndex root = new InMemoryIndex();
        InMemoryIndex temp = (InMemoryIndex) root.newEmpty();
        temp.add(classFile("file:///src/", "com/Foo.class", "com/Foo"));
        temp.add(classFile("file:///src/", "com/Bar.class", "com/Bar"));

        assertNotNull(temp.localStrings());
        assertTrue(temp.localStrings().size() > 1);

        root.addAll(temp);

        assertEquals(2, root.entryCount());
        List<TypeEntry> foo = root.getAll("com/Foo");
        assertEquals(1, foo.size());
        assertEquals("com/Foo", foo.get(0).jvmOwnerName());
        assertEquals("file:///src/", foo.get(0).sourceUri());
        assertInstanceOf(ClassFileTypeEntry.class, foo.get(0));
        assertEquals("com/Foo.class", ((ClassFileTypeEntry) foo.get(0)).resourcePath());
        assertEquals(1, root.getAll("com/Bar").size());
    }

    @Test
    void concurrentAddsIntoLocalTempAreSafe() throws Exception {
        InMemoryIndex root = new InMemoryIndex();
        InMemoryIndex temp = (InMemoryIndex) root.newEmpty();
        int n = 64;
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(n);
        for (int i = 0; i < n; i++) {
            final int idx = i;
            pool.submit(() -> {
                try {
                    start.await();
                    temp.add(classFile("jar:file:///lib.jar!/", "p/T" + idx + ".class", "p/T" + idx));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertTrue(done.await(30, TimeUnit.SECONDS));
        pool.shutdown();
        root.addAll(temp);
        assertEquals(n, root.entryCount());
        assertEquals(1, root.getAll("p/T0").size());
        assertEquals(1, root.getAll("p/T63").size());
    }

    private static ClassFileTypeEntry classFile(String sourceUri, String path, String jvm) {
        return new ClassFileTypeEntry(
                path,
                sourceUri,
                jvm,
                0x0021,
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
