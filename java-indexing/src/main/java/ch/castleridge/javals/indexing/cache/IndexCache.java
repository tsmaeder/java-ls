/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.cache;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

import ch.castleridge.javals.indexing.identifier.IdentifierIndexKind;
import ch.castleridge.javals.indexing.index.InMemoryIndex;
import ch.castleridge.javals.indexing.index.Index;
import ch.castleridge.javals.indexing.scan.SourceFingerprint;

/**
 * Per-user on-disk index cache for workspace-external sources.
 *
 * <p>{@link #tryLoadInto} is synchronous (scan thread). {@link #enqueueWrite}
 * returns immediately; prefer enqueueing only after the scan phase so encode
 * work does not contend with indexing CPUs.
 */
public final class IndexCache implements AutoCloseable {

    private final IndexCachePaths paths;
    private final IndexCacheWriter writer;
    private final Consumer<String> log;

    public IndexCache(IndexCachePaths paths, Consumer<String> log) {
        this.paths = Objects.requireNonNull(paths, "paths");
        this.log = log == null ? msg -> {} : log;
        this.writer = new IndexCacheWriter(this.paths, this.log);
    }

    public static IndexCache userDefault(Consumer<String> log) {
        return new IndexCache(IndexCachePaths.userDefault(), log);
    }

    public IndexCachePaths paths() {
        return paths;
    }

    /**
     * Load a valid cache entry directly into {@code into} (preferred).
     * Avoids building a temporary index and a second secondary-index merge.
     */
    public boolean tryLoadInto(CacheKey key, SourceFingerprint fingerprint,
                               String liveSourceUri, IdentifierIndexKind kind, Index into) {
        if (key == null || fingerprint == null || liveSourceUri == null || kind == null
                || !(into instanceof InMemoryIndex mem)) {
            return false;
        }
        Path root = paths.root();
        // Fast miss when the cache directory has never been created.
        if (!Files.isDirectory(root)) {
            return false;
        }
        Path file = paths.resolve(key);
        if (!Files.isRegularFile(file)) {
            return false;
        }
        try (var in = Files.newInputStream(file)) {
            IndexCacheSlice slice = IndexCacheFormat.readSliceIfValid(
                    in, key, fingerprint, liveSourceUri, kind);
            if (slice == null) {
                return false;
            }
            mem.importCacheSlice(slice.processTypeBlobs(), slice.modules(), slice.identifiers());
            return true;
        } catch (Exception e) {
            log.accept("Index cache load failed for " + key.id() + ": "
                    + e.getClass().getSimpleName() + ": " + e.getMessage());
            try {
                Files.deleteIfExists(file);
            } catch (Exception ignored) {
                // leave for overwrite
            }
            return false;
        }
    }

    /**
     * Load into a new index (tests / callers that need a standalone slice).
     */
    public Optional<InMemoryIndex> tryLoad(CacheKey key, SourceFingerprint fingerprint,
                                           String liveSourceUri, IdentifierIndexKind kind) {
        InMemoryIndex index = new InMemoryIndex(kind);
        if (tryLoadInto(key, fingerprint, liveSourceUri, kind, index)) {
            return Optional.of(index);
        }
        return Optional.empty();
    }

    /** Queue an async write after a successful scan miss. */
    public void enqueueWrite(CacheKey key, SourceFingerprint fingerprint, CacheWritePayload payload) {
        writer.enqueue(key, fingerprint, payload);
    }

    /** Capture then enqueue; drops the live temp-index secondary maps from the write queue. */
    public void enqueueWrite(CacheKey key, SourceFingerprint fingerprint, InMemoryIndex snapshot) {
        if (snapshot == null) return;
        writer.enqueue(key, fingerprint, CacheWritePayload.capture(snapshot));
    }

    /** Wait until pending writes drain (tests). */
    public void awaitIdle(long timeoutMillis) throws InterruptedException {
        writer.awaitIdle(timeoutMillis);
    }

    @Override
    public void close() {
        try {
            writer.awaitIdle(30_000);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        writer.close();
    }
}
