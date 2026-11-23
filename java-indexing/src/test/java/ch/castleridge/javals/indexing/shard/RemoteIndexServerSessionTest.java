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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import ch.castleridge.javals.indexing.scan.JarInput;

class RemoteIndexServerSessionTest {

    @TempDir
    Path temp;

    @Test
    void tcpSessionFiltersAndReturnsTypes() throws Exception {
        Path jar = temp.resolve("dep.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry("Hello.java"));
            out.write("package demo; public class Hello {}".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        JarInput input = new JarInput(jar);

        try (IndexTcpServer server = new IndexTcpServer(0)) {
            server.start();
            try (RemoteIndexServerSession session =
                    RemoteIndexServerSession.connect("127.0.0.1:" + server.port())) {
                session.ensureIndexed(input);
                session.setInterestFilter(Set.of(input.sourceUri()));
                assertTrue(session.contains("demo/Hello"));
                assertEquals(1, session.getAll("demo/Hello").size());
                assertEquals("demo/Hello", session.getAll("demo/Hello").get(0).jvmOwnerName());

                session.setInterestFilter(Set.of());
                assertFalse(session.contains("demo/Hello"));
            }
        }
    }
}
