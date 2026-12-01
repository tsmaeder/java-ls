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
import java.util.concurrent.atomic.AtomicInteger;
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
 */
public final class StringTable {

    private static final int CHUNK_BITS = 12; // 4096 strings per chunk
    private static final int CHUNK_SIZE = 1 << CHUNK_BITS;
    private static final int CHUNK_MASK = CHUNK_SIZE - 1;
    private static final int MAX_CHUNKS = 1 << 14; // up to ~67M strings

    private static final CompactConcurrentIntHashMap<String> TO_ID =
            new CompactConcurrentIntHashMap<>(1 << 14);
    private static final AtomicReferenceArray<String[]> CHUNKS =
            new AtomicReferenceArray<>(MAX_CHUNKS);
    /** Next id to allocate; starts at 1 because 0 means null. */
    private static final AtomicInteger NEXT_ID = new AtomicInteger(1);

    static {
        // Pre-allocate the first chunk so the common first-write path
        // never races on chunk creation.
        CHUNKS.set(0, new String[CHUNK_SIZE]);
    }

    private StringTable() {}

    /**
     * Return a stable id for {@code s}. {@code null} maps to {@code 0}.
     * Concurrent callers racing on the same string all observe the same id.
     */
    public static int intern(String s) {
        if (s == null) return 0;
        return TO_ID.computeIfAbsent(s, value -> {
            int id = NEXT_ID.getAndIncrement();
            store(id, value);
            return id;
        });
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
}
