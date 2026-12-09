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
package ch.castleridge.javals.indexing.model;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;

import ch.castleridge.javals.indexing.collections.CompactConcurrentIntHashMap;

/**
 * Process-wide, thread-safe, append-only int↔String arena used by
 * {@link TypeEntryCodec}. Blobs store string fields as integer ids into this
 * table rather than encoding UTF-8 inline, so common names
 * ({@code java/lang/Object}, {@code <init>}, shared {@code sourceUri}s, …)
 * collapse to a single entry across the whole index.
 *
 * <p>Id {@code 0} is reserved for {@code null}.
 *
 * <p>Implementation is selected once at class init via
 * {@code -Djavals.stringtable=chm|compact|sharded} (default {@code chm}):
 * <ul>
 *   <li>{@code chm} — {@link ConcurrentHashMap} (bin-locked; production default)</li>
 *   <li>{@code compact} — single {@link CompactConcurrentIntHashMap}</li>
 *   <li>{@code sharded} — 16 compact maps striped by hash</li>
 * </ul>
 * Optional {@code -Djavals.stringtable.capacity=&lt;n&gt;} sets the initial map
 * capacity hint (default 1&lt;&lt;20 for chm, 16384 for compact/sharded).
 * Optional {@code -Djavals.stringtable.timing=true} enables per-call nano timing
 * for {@link #formatStats()} {@code internCpuMs}.
 * Thread-local hit cache is on by default; disable with
 * {@code -Djavals.stringtable.tlcache=false}.
 */
public final class StringTable {

    private static final int CHUNK_BITS = 12; // 4096 strings per chunk
    private static final int CHUNK_SIZE = 1 << CHUNK_BITS;
    private static final int CHUNK_MASK = CHUNK_SIZE - 1;
    private static final int MAX_CHUNKS = 1 << 14; // up to ~67M strings

    private static final AtomicReferenceArray<String[]> CHUNKS =
            new AtomicReferenceArray<>(MAX_CHUNKS);
    /** Next id to allocate; starts at 1 because 0 means null. */
    private static final AtomicInteger NEXT_ID = new AtomicInteger(1);

    private static final AtomicLong INTERN_CALLS = new AtomicLong();
    private static final AtomicLong INTERN_NS = new AtomicLong();
    private static final AtomicLong BACKEND_CALLS = new AtomicLong();
    private static final AtomicLong CACHE_HITS = new AtomicLong();

    private static final String IMPL_NAME;
    private static final boolean TIMING;
    private static final boolean THREAD_LOCAL_CACHE;
    private static final Backend BACKEND;
    private static final ThreadLocal<ThreadCache> THREAD_CACHE;

    static {
        CHUNKS.set(0, new String[CHUNK_SIZE]);
        String impl = System.getProperty("javals.stringtable", "chm").trim().toLowerCase();
        int capacity = Integer.getInteger("javals.stringtable.capacity", -1);
        IMPL_NAME = impl;
        TIMING = Boolean.getBoolean("javals.stringtable.timing");
        THREAD_LOCAL_CACHE = !System.getProperty("javals.stringtable.tlcache", "true")
                .equalsIgnoreCase("false");
        BACKEND = switch (impl) {
            case "compact" -> new CompactBackend(capacity > 0 ? capacity : 1 << 14);
            case "sharded" -> new ShardedCompactBackend(capacity > 0 ? capacity : 1 << 14);
            default -> new ChmBackend(capacity > 0 ? capacity : 1 << 20);
        };
        THREAD_CACHE = THREAD_LOCAL_CACHE ? ThreadLocal.withInitial(ThreadCache::new) : null;
    }

    private StringTable() {}

    /**
     * Return a stable id for {@code s}. {@code null} maps to {@code 0}.
     * Concurrent callers racing on the same string all observe the same id.
     */
    public static int intern(String s) {
        if (s == null) return 0;
        INTERN_CALLS.incrementAndGet();
        if (THREAD_CACHE != null) {
            ThreadCache cache = THREAD_CACHE.get();
            Integer cached = cache.get(s);
            if (cached != null) {
                CACHE_HITS.incrementAndGet();
                return cached;
            }
            int id = internBackend(s);
            cache.put(s, id);
            return id;
        }
        return internBackend(s);
    }

    private static int internBackend(String s) {
        BACKEND_CALLS.incrementAndGet();
        if (!TIMING) {
            return BACKEND.intern(s);
        }
        long t0 = System.nanoTime();
        try {
            return BACKEND.intern(s);
        } finally {
            INTERN_NS.addAndGet(System.nanoTime() - t0);
        }
    }

    /**
     * Intern every entry of a dense id→string table (index {@code 0} is
     * {@code null}). Returns {@code map} where {@code map[i] = intern(strings.get(i))}
     * so blob uvarints can be rewritten without per-occurrence intern calls.
     */
    public static int[] internAll(List<String> strings) {
        if (strings == null || strings.isEmpty()) {
            return new int[]{0};
        }
        int[] map = new int[strings.size()];
        for (int i = 1; i < strings.size(); i++) {
            map[i] = intern(strings.get(i));
        }
        return map;
    }

    /** Reverse lookup; id {@code 0} returns {@code null}. */
    public static String get(int id) {
        if (id <= 0) return null;
        int chunkIndex = id >>> CHUNK_BITS;
        String[] chunk = CHUNKS.get(chunkIndex);
        if (chunk == null) return null;
        return chunk[id & CHUNK_MASK];
    }

    /** Unique non-null strings currently stored (approx; includes any raced orphans for chm). */
    public static int size() {
        return Math.max(0, NEXT_ID.get() - 1);
    }

    public static String implName() {
        return IMPL_NAME;
    }

    /** Total {@link #intern} invocations (including thread-local cache hits). */
    public static long internCalls() {
        return INTERN_CALLS.get();
    }

    /** Invocations that reached the process-wide backend map. */
    public static long backendCalls() {
        return BACKEND_CALLS.get();
    }

    public static long cacheHits() {
        return CACHE_HITS.get();
    }

    public static long internNanos() {
        return INTERN_NS.get();
    }

    public static String formatStats() {
        long calls = internCalls();
        long backend = backendCalls();
        long hits = cacheHits();
        StringBuilder sb = new StringBuilder();
        sb.append("StringTable[").append(IMPL_NAME);
        if (THREAD_LOCAL_CACHE) {
            sb.append("+tl");
        }
        sb.append("]: unique≈").append(size())
                .append(", internCalls=").append(calls)
                .append(", backendCalls=").append(backend);
        if (THREAD_LOCAL_CACHE) {
            sb.append(", tlHits=").append(hits);
        }
        if (TIMING) {
            long ns = internNanos();
            sb.append(", internCpuMs=").append(ns / 1_000_000L);
            if (backend > 0) {
                sb.append(", ns/backendCall=").append(ns / backend);
            }
        }
        return sb.toString();
    }

    private static void store(int id, String value) {
        int chunkIndex = id >>> CHUNK_BITS;
        String[] chunk = CHUNKS.get(chunkIndex);
        if (chunk == null) {
            String[] created = new String[CHUNK_SIZE];
            if (!CHUNKS.compareAndSet(chunkIndex, null, created)) {
                chunk = CHUNKS.get(chunkIndex);
            } else {
                chunk = created;
            }
        }
        chunk[id & CHUNK_MASK] = value;
    }

    private interface Backend {
        int intern(String s);
    }

    private static final class CompactBackend implements Backend {
        private final CompactConcurrentIntHashMap<String> toId;

        CompactBackend(int capacity) {
            this.toId = new CompactConcurrentIntHashMap<>(capacity);
        }

        @Override
        public int intern(String s) {
            return toId.computeIfAbsent(s, value -> {
                int id = NEXT_ID.getAndIncrement();
                store(id, value);
                return id;
            });
        }
    }

    /** Stripe compact maps to cut single-lock contention during parallel indexing. */
    private static final class ShardedCompactBackend implements Backend {
        private static final int SHARDS = 16;
        private static final int SHARD_MASK = SHARDS - 1;
        private final CompactConcurrentIntHashMap<String>[] maps;

        @SuppressWarnings("unchecked")
        ShardedCompactBackend(int capacityPerShard) {
            maps = new CompactConcurrentIntHashMap[SHARDS];
            int per = Math.max(16, capacityPerShard / SHARDS);
            for (int i = 0; i < SHARDS; i++) {
                maps[i] = new CompactConcurrentIntHashMap<>(per);
            }
        }

        @Override
        public int intern(String s) {
            int shard = spread(s.hashCode()) & SHARD_MASK;
            return maps[shard].computeIfAbsent(s, value -> {
                int id = NEXT_ID.getAndIncrement();
                store(id, value);
                return id;
            });
        }

        private static int spread(int h) {
            return h ^ (h >>> 16);
        }
    }

    /** ConcurrentHashMap backend; {@link ConcurrentHashMap#compute} avoids orphan ids. */
    private static final class ChmBackend implements Backend {
        private final ConcurrentHashMap<String, Integer> toId;

        ChmBackend(int capacity) {
            this.toId = new ConcurrentHashMap<>(capacity);
        }

        @Override
        public int intern(String s) {
            Integer existing = toId.get(s);
            if (existing != null) {
                return existing;
            }
            return toId.compute(s, (key, prev) -> {
                if (prev != null) {
                    return prev;
                }
                int id = NEXT_ID.getAndIncrement();
                store(id, key);
                return id;
            });
        }
    }

    /** Per-thread hit cache; wiped when full (no LRU). Cap 2048 entries. */
    private static final class ThreadCache {
        private static final int CAP = 2048;
        private final java.util.HashMap<String, Integer> map = new java.util.HashMap<>(CAP);

        Integer get(String s) {
            return map.get(s);
        }

        void put(String s, int id) {
            if (map.size() >= CAP) {
                map.clear();
            }
            map.put(s, id);
        }
    }
}
