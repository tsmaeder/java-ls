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
package ch.castleridge.javals.indexing.scan;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import ch.castleridge.javals.indexing.FileIndexerRegistry;

/**
 * A single {@code .jar} file.
 *
 * <p>Enumeration runs on the caller (scanner driver) thread. Entry inflation
 * is deferred to {@link ResourceSink.BytesProvider#get()} so the fork-join
 * pool can decompress in parallel with class indexing. The returned lease is
 * the open {@link JarFile}; close it only after all providers have finished.
 */
public record JarInput(Path jar, ScanCollector collector) implements InputSource {

    public JarInput(Path jar) {
        this(jar, null);
    }

    @Override
    public AutoCloseable walk(ResourceSink sink) throws IOException {
        JarFile jf = new JarFile(jar.toFile());
        try {
            Enumeration<JarEntry> entries = jf.entries();
            while (entries.hasMoreElements()) {
                JarEntry e = entries.nextElement();
                if (e.isDirectory()) continue;
                String name = e.getName();
                String simple = simpleName(name);
                if (isIndexable(simple)) {
                    recordStats(simple, e.getSize());
                    // Capture the entry name only: JarEntry objects from the
                    // enumeration are not safe to hand to worker threads.
                    String entryName = name;
                    sink.accept(entryName, simple, () -> readEntry(jf, entryName));
                }
            }
            return jf;
        } catch (IOException | RuntimeException ex) {
            try {
                jf.close();
            } catch (IOException suppressed) {
                ex.addSuppressed(suppressed);
            }
            if (ex instanceof IOException ioe) {
                throw ioe;
            }
            throw ex;
        }
    }

    /**
     * Opens a stream under the ZipFile monitor, then inflates outside the lock
     * so concurrent workers can decompress in parallel.
     */
    static byte[] readEntry(JarFile jf, String entryName) throws IOException {
        InputStream in;
        synchronized (jf) {
            JarEntry e = jf.getJarEntry(entryName);
            if (e == null) {
                throw new IOException("missing jar entry: " + entryName);
            }
            in = jf.getInputStream(e);
        }
        try (in) {
            return in.readAllBytes();
        }
    }

    private void recordStats(String simple, long entrySize) {
        if (collector == null) return;
        String ext = FileIndexerRegistry.extensionOf(simple);
        collector.addFile(ext);
        if (FileIndexerRegistry.EXT_CLASS.equals(ext) && entrySize >= 0) {
            collector.addClassFileBytes(entrySize);
        }
    }

    @Override
    public String sourceUri() {
        // Join prefix for entries inside the jar: resourceUri = sourceUri + entry.
        return "jar:" + jar.toUri() + "!/";
    }

    private static String simpleName(String entryName) {
        int slash = entryName.lastIndexOf('/');
        return slash < 0 ? entryName : entryName.substring(slash + 1);
    }

    private static boolean isIndexable(String name) {
        return FileIndexerRegistry.isIndexableFileName(name);
    }
}
