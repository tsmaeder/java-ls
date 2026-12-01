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
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;

import ch.castleridge.javals.indexing.FileIndexerRegistry;

/** Directory on the local filesystem, walked recursively. */
public record DirInput(Path root, ScanCollector collector) implements InputSource {

    public DirInput(Path root) {
        this(root, null);
    }

    @Override
    public AutoCloseable walk(ResourceSink sink) throws IOException {
        if (!Files.exists(root)) {
            return InputSource.NO_LEASE;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                String name = file.getFileName().toString();
                if (isIndexable(name)) {
                    String relativePath = root.relativize(file).toString().replace('\\', '/');
                    recordStats(name, attrs.size());
                    sink.accept(relativePath, name, () -> Files.readAllBytes(file));
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return InputSource.NO_LEASE;
    }

    private void recordStats(String name, long size) {
        if (collector == null) return;
        String ext = FileIndexerRegistry.extensionOf(name);
        collector.addFile(ext);
        if (FileIndexerRegistry.EXT_CLASS.equals(ext)) {
            collector.addClassFileBytes(size);
        }
    }

    @Override
    public String sourceUri() {
        String uri = root.toUri().toString();
        return uri.endsWith("/") ? uri : uri + "/";
    }

    private static boolean isIndexable(String name) {
        return FileIndexerRegistry.isIndexableFileName(name);
    }
}
