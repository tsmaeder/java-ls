/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.shard;

import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

import ch.castleridge.javals.indexing.FileIndexerRegistry;
import ch.castleridge.javals.indexing.identifier.IdentifierIndexKind;
import ch.castleridge.javals.indexing.index.InMemoryIndex;
import ch.castleridge.javals.indexing.scan.Scanner;

/**
 * In-process index server: one shared {@link InMemoryIndex}, many filtered
 * {@link IndexServerSession}s. Used as the fake remote in unit tests and as
 * the store behind the TCP server process.
 */
public final class LocalIndexServer implements AutoCloseable {

    private final InMemoryIndex index;
    private final FileIndexerRegistry indexers;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile boolean closed;

    public LocalIndexServer() {
        this(FileIndexerRegistry.defaults(), IdentifierIndexKind.BLOOM);
    }

    public LocalIndexServer(FileIndexerRegistry indexers, IdentifierIndexKind kind) {
        this.indexers = indexers == null ? FileIndexerRegistry.defaults() : indexers;
        this.index = new InMemoryIndex(kind == null ? IdentifierIndexKind.BLOOM : kind);
    }

    public IndexServerSession openSession() {
        checkOpen();
        return new LocalIndexServerSession(this);
    }

    InMemoryIndex index() {
        return index;
    }

    FileIndexerRegistry indexers() {
        return indexers;
    }

    void lock() {
        lock.lock();
    }

    void unlock() {
        lock.unlock();
    }

    void ensureIndexedLocked(ch.castleridge.javals.indexing.scan.InputSource source) {
        if (source == null || source.sourceUri() == null) {
            return;
        }
        index.putSource(source.sourceUri(), index.newEmpty());
        Scanner scanner = new Scanner(indexers);
        scanner.scan(java.util.List.of(source), index);
    }

    void dropSourceLocked(String sourceUri) {
        if (sourceUri == null) {
            return;
        }
        index.putSource(sourceUri, index.newEmpty());
    }

    private void checkOpen() {
        if (closed) {
            throw new IllegalStateException("LocalIndexServer is closed");
        }
    }

    @Override
    public void close() {
        closed = true;
    }

    @Override
    public String toString() {
        return "LocalIndexServer{entries=" + index.entryCount() + "}";
    }

    static void requireNonNullSource(ch.castleridge.javals.indexing.scan.InputSource source) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(source.sourceUri(), "sourceUri");
    }
}
