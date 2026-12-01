/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.cache;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Consumer;

import ch.castleridge.javals.indexing.scan.SourceFingerprint;

/**
 * Single-thread background writer: coalesces duplicate {@link CacheKey}s
 * (latest snapshot wins) and atomically replaces {@code .jix} files.
 */
public final class IndexCacheWriter implements AutoCloseable {

    private final IndexCachePaths paths;
    private final Consumer<String> log;
    private final LinkedBlockingQueue<Object> wake = new LinkedBlockingQueue<>();
    private final Object coalesceLock = new Object();
    private final Map<CacheKey, WriteRequest> pending = new LinkedHashMap<>();
    private final Thread thread;
    private volatile boolean closed;
    private volatile boolean writing;
    private static final Object WAKE = new Object();

    public IndexCacheWriter(IndexCachePaths paths, Consumer<String> log) {
        this.paths = Objects.requireNonNull(paths, "paths");
        this.log = log == null ? msg -> {} : log;
        this.thread = new Thread(this::runLoop, "java-ls-index-cache-writer");
        this.thread.setDaemon(true);
        this.thread.setPriority(Thread.MIN_PRIORITY);
        this.thread.start();
    }

    /**
     * Enqueue a compact payload for {@code key}. Prefer
     * {@link CacheWritePayload#capture} so full temp indexes are not retained.
     */
    public void enqueue(CacheKey key, SourceFingerprint fingerprint, CacheWritePayload payload) {
        if (closed || key == null || fingerprint == null || payload == null) {
            return;
        }
        WriteRequest req = new WriteRequest(key, fingerprint, payload);
        synchronized (coalesceLock) {
            pending.put(key, req);
        }
        wake.offer(WAKE);
    }

    /** Block until the coalesced queue is empty and no write is in flight (for tests). */
    public void awaitIdle(long timeoutMillis) throws InterruptedException {
        long deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
        while (System.nanoTime() < deadline) {
            synchronized (coalesceLock) {
                if (pending.isEmpty() && wake.isEmpty() && !writing) {
                    return;
                }
            }
            Thread.sleep(10);
        }
        throw new InterruptedException("index cache writer did not idle within " + timeoutMillis + "ms");
    }

    @Override
    public void close() {
        closed = true;
        wake.offer(WAKE);
        thread.interrupt();
    }

    private void runLoop() {
        while (!closed || hasPending()) {
            try {
                wake.take();
            } catch (InterruptedException ie) {
                if (closed) break;
                Thread.currentThread().interrupt();
                continue;
            }
            WriteRequest next;
            synchronized (coalesceLock) {
                if (pending.isEmpty()) {
                    continue;
                }
                Map.Entry<CacheKey, WriteRequest> first = pending.entrySet().iterator().next();
                next = first.getValue();
                pending.remove(first.getKey());
                writing = true;
            }
            try {
                IndexCacheFormat.writeFile(
                        paths.resolve(next.key()), next.key(), next.fingerprint(), next.payload());
            } catch (Exception e) {
                log.accept("Index cache write failed for " + next.key().id() + ": "
                        + e.getClass().getSimpleName() + ": " + e.getMessage());
            } finally {
                writing = false;
            }
        }
    }

    private boolean hasPending() {
        synchronized (coalesceLock) {
            return !pending.isEmpty();
        }
    }

    private record WriteRequest(CacheKey key, SourceFingerprint fingerprint, CacheWritePayload payload) {}
}
