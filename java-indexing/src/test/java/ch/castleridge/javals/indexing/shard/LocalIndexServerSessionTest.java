/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.shard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import ch.castleridge.javals.indexing.FileIndexerRegistry;
import ch.castleridge.javals.indexing.bytecode.BytecodeIndexer;
import ch.castleridge.javals.indexing.scan.JarInput;
import ch.castleridge.javals.indexing.source.SourceIndexer;

class LocalIndexServerSessionTest {

    @TempDir
    Path temp;

    @Test
    void interestFilterHidesUninterestedSources() throws Exception {
        Path jarA = writeSourceJar(temp.resolve("a.jar"), "A.java", "package p; class A {}");
        Path jarB = writeSourceJar(temp.resolve("b.jar"), "B.java", "package p; class B {}");
        JarInput a = new JarInput(jarA);
        JarInput b = new JarInput(jarB);

        try (LocalIndexServer server = new LocalIndexServer(registry(), null);
                IndexServerSession session = server.openSession()) {
            session.ensureIndexed(a);
            session.ensureIndexed(b);

            session.setInterestFilter(Set.of(a.sourceUri()));
            assertTrue(session.contains("p/A"));
            assertFalse(session.contains("p/B"));
            assertEquals(1, session.entryCount());

            session.setInterestFilter(Set.of(a.sourceUri(), b.sourceUri()));
            assertTrue(session.contains("p/A"));
            assertTrue(session.contains("p/B"));
            assertEquals(2, session.entryCount());

            session.setInterestFilter(Set.of());
            assertFalse(session.contains("p/A"));
            assertEquals(0, session.entryCount());
        }
    }

    @Test
    void dropSourceRemovesFromSharedStore() throws Exception {
        Path jar = writeSourceJar(temp.resolve("c.jar"), "C.java", "class C {}");
        JarInput input = new JarInput(jar);

        try (LocalIndexServer server = new LocalIndexServer(registry(), null);
                IndexServerSession s1 = server.openSession();
                IndexServerSession s2 = server.openSession()) {
            s1.ensureIndexed(input);
            s1.setInterestFilter(Set.of(input.sourceUri()));
            s2.setInterestFilter(Set.of(input.sourceUri()));
            assertTrue(s1.contains("C"));
            assertTrue(s2.contains("C"));

            s1.dropSource(input.sourceUri());
            assertFalse(s1.contains("C"));
            assertFalse(s2.contains("C"));
        }
    }

    @Test
    void ensureIndexedSkipsWhenFingerprintUnchanged() throws Exception {
        Path jar = writeSourceJar(temp.resolve("skip.jar"), "Skip.java", "package p; class Skip {}");
        JarInput input = new JarInput(jar);
        long originalSize = Files.size(jar);
        FileTime originalMtime = Files.getLastModifiedTime(jar);

        try (LocalIndexServer server = new LocalIndexServer(registry(), null);
                IndexServerSession session = server.openSession()) {
            session.ensureIndexed(input);
            session.setInterestFilter(Set.of(input.sourceUri()));
            assertTrue(session.contains("p/Skip"));
            assertEquals(1, session.entryCount());

            // Different jar contents, but size+mtime forged to match the stored
            // fingerprint — ensure must skip and keep the old index entries.
            writeSourceJar(jar, "Other.java", "package p; class Other {}");
            byte[] changed = Files.readAllBytes(jar);
            if (changed.length < originalSize) {
                byte[] padded = new byte[(int) originalSize];
                System.arraycopy(changed, 0, padded, 0, changed.length);
                Files.write(jar, padded);
            } else if (changed.length > originalSize) {
                // Rebuild with a shorter source name so the jar fits.
                writeSourceJar(jar, "O.java", "package p; class O {}");
                changed = Files.readAllBytes(jar);
                byte[] padded = new byte[(int) originalSize];
                System.arraycopy(changed, 0, padded, 0, Math.min(changed.length, padded.length));
                Files.write(jar, padded);
            }
            assertEquals(originalSize, Files.size(jar));
            Files.setLastModifiedTime(jar, originalMtime);

            session.ensureIndexed(input);
            assertTrue(session.contains("p/Skip"));
            assertFalse(session.contains("p/Other"));
            assertFalse(session.contains("p/O"));
            assertEquals(1, session.entryCount());
        }
    }

    @Test
    void ensureIndexedRescansWhenFingerprintChanges() throws Exception {
        Path jar = temp.resolve("chg.jar");
        writeSourceJar(jar, "Old.java", "package p; class Old {}");
        JarInput input = new JarInput(jar);

        try (LocalIndexServer server = new LocalIndexServer(registry(), null);
                IndexServerSession session = server.openSession()) {
            session.ensureIndexed(input);
            session.setInterestFilter(Set.of(input.sourceUri()));
            assertTrue(session.contains("p/Old"));
            assertFalse(session.contains("p/New"));

            writeSourceJar(jar, "New.java", "package p; class New {}");
            Files.setLastModifiedTime(jar, FileTime.fromMillis(System.currentTimeMillis() + 2_000L));

            session.ensureIndexed(input);
            assertFalse(session.contains("p/Old"));
            assertTrue(session.contains("p/New"));
            assertEquals(1, session.entryCount());
        }
    }

    @Test
    void ensureIndexedRescansAfterDrop() throws Exception {
        Path jar = writeSourceJar(temp.resolve("drop.jar"), "D.java", "package p; class D {}");
        JarInput input = new JarInput(jar);

        try (LocalIndexServer server = new LocalIndexServer(registry(), null);
                IndexServerSession session = server.openSession()) {
            session.ensureIndexed(input);
            session.setInterestFilter(Set.of(input.sourceUri()));
            assertTrue(session.contains("p/D"));

            session.dropSource(input.sourceUri());
            assertFalse(session.contains("p/D"));

            session.ensureIndexed(input);
            session.setInterestFilter(Set.of(input.sourceUri()));
            assertTrue(session.contains("p/D"));
            assertEquals(1, session.entryCount());
        }
    }

    @Test
    void fanoutMergesLocalAndRemote() throws Exception {
        Path jar = writeSourceJar(temp.resolve("lib.jar"), "Lib.java", "package lib; class Lib {}");
        JarInput jarInput = new JarInput(jar);

        try (LocalIndexServer server = new LocalIndexServer(registry(), null);
                IndexServerSession remote = server.openSession()) {
            remote.ensureIndexed(jarInput);

            FanoutIndex fanout = new FanoutIndex(
                    ch.castleridge.javals.indexing.identifier.IdentifierIndexKind.BLOOM,
                    java.util.Map.of("maven", remote));
            fanout.assignRemote(jarInput.sourceUri(), "maven");
            fanout.local().add(new ch.castleridge.javals.indexing.model.SourceTypeEntry(
                    "App.java",
                    "file:///ws/",
                    "App",
                    0,
                    ch.castleridge.javals.indexing.model.TypeDeclKind.CLASS,
                    null,
                    ch.castleridge.javals.indexing.model.EmptyArrays.TYPE,
                    ch.castleridge.javals.indexing.model.EmptyArrays.TYPE_PARAM,
                    ch.castleridge.javals.indexing.model.EmptyArrays.FIELD,
                    ch.castleridge.javals.indexing.model.EmptyArrays.METHOD,
                    ch.castleridge.javals.indexing.model.EmptyArrays.STRING,
                    ch.castleridge.javals.indexing.model.EmptyArrays.TYPE_REF,
                    ch.castleridge.javals.indexing.model.EmptyArrays.RECORD_COMPONENT,
                    ch.castleridge.javals.indexing.model.EmptyArrays.ANNOTATION_REF,
                    null));

            assertTrue(fanout.contains("App"));
            assertTrue(fanout.contains("lib/Lib"));
            assertEquals(2, fanout.size());
        }
    }

    private static FileIndexerRegistry registry() {
        return FileIndexerRegistry.of(SourceIndexer.javac(), BytecodeIndexer.asm());
    }

    private static Path writeSourceJar(Path jar, String entryName, String contents) throws IOException {
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry(entryName));
            out.write(contents.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return jar;
    }
}
