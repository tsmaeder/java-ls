/**
 * Copyright 2026 by Anysphere Inc.
 * 
 * Licensed under the MIT License.
 * 
 * SPDX-License-Identifier: MIT
 *
 * Author: Thomas Mäder, Castle Ridge Software

 */
package ch.castleridge.javals.indexing.bloom;

import java.util.Collection;

/**
 * A compact, immutable bloom filter over identifier simple names.
 *
 * <p>Built per indexed resource (source compilation unit or classfile)
 * during indexing; after construction the filter is thread-safe for
 * concurrent {@link #mightContain} queries.
 */
public final class IdentifierBloomFilter {

    private static final double TARGET_FPR = 0.001;
    private static final int MIN_BITS = 64;
    private static final int MAX_HASH_FUNCTIONS = 16;

    private final long[] bits;
    private final int bitCount;
    private final int hashCount;

    private IdentifierBloomFilter(long[] bits, int bitCount, int hashCount) {
        this.bits = bits;
        this.bitCount = bitCount;
        this.hashCount = hashCount;
    }

    /** Reconstruct a filter from a previously persisted bit set. */
    public static IdentifierBloomFilter fromBits(long[] bits, int bitCount, int hashCount) {
        if (bits == null || bits.length == 0) {
            throw new IllegalArgumentException("bits must be non-empty");
        }
        if (bitCount <= 0 || hashCount <= 0) {
            throw new IllegalArgumentException("bitCount and hashCount must be positive");
        }
        return new IdentifierBloomFilter(bits.clone(), bitCount, hashCount);
    }

    public long[] bits() {
        return bits.clone();
    }

    /** Uncloned bit words for trusted persistence writers. */
    public long[] bitsRef() {
        return bits;
    }

    public int bitCount() {
        return bitCount;
    }

    public int hashCount() {
        return hashCount;
    }

    /**
     * Build a filter sized for {@code expectedElements} distinct names.
     */
    public static IdentifierBloomFilter create(Collection<? extends CharSequence> names) {
        int n = names.size();
        if (n == 0) {
            return new IdentifierBloomFilter(new long[1], MIN_BITS, 1);
        }
        int bitCount = Math.max(MIN_BITS, optimalBitCount(n, TARGET_FPR));
        int hashCount = Math.min(MAX_HASH_FUNCTIONS, optimalHashCount(bitCount, n));
        int wordCount = (bitCount + 63) >>> 6;
        long[] bits = new long[wordCount];
        for (CharSequence name : names) {
            addTo(bits, bitCount, hashCount, name);
        }
        return new IdentifierBloomFilter(bits, bitCount, hashCount);
    }

    public boolean mightContain(CharSequence name) {
        if (name == null || name.isEmpty()) return false;
        int h1 = hash1(name);
        int h2 = hash2(name);
        for (int i = 0; i < hashCount; i++) {
            int combined = h1 + i * h2;
            int index = Math.floorMod(combined, bitCount);
            if (!isSet(bits, index)) return false;
        }
        return true;
    }

    private static void addTo(long[] bits, int bitCount, int hashCount, CharSequence name) {
        int h1 = hash1(name);
        int h2 = hash2(name);
        for (int i = 0; i < hashCount; i++) {
            int combined = h1 + i * h2;
            int index = Math.floorMod(combined, bitCount);
            set(bits, index);
        }
    }

    private static boolean isSet(long[] bits, int index) {
        int word = index >>> 6;
        int bit = index & 63;
        return (bits[word] & (1L << bit)) != 0;
    }

    private static void set(long[] bits, int index) {
        int word = index >>> 6;
        int bit = index & 63;
        bits[word] |= (1L << bit);
    }

    private static int optimalBitCount(int n, double fpr) {
        double m = -n * Math.log(fpr) / (Math.log(2) * Math.log(2));
        return (int) Math.ceil(m);
    }

    private static int optimalHashCount(int bitCount, int n) {
        double k = (bitCount / (double) n) * Math.log(2);
        return Math.max(1, (int) Math.round(k));
    }

    /** FNV-1a 32-bit. */
    private static int hash1(CharSequence s) {
        int h = 0x811c9dc5;
        for (int i = 0; i < s.length(); i++) {
            h ^= s.charAt(i);
            h *= 0x01000193;
        }
        return h;
    }

    /** FNV-1a 32-bit with alternate offset basis; odd so double-hash stride ≠ 0. */
    private static int hash2(CharSequence s) {
        int h = 0xcbf29ce4;
        for (int i = 0; i < s.length(); i++) {
            h ^= s.charAt(i);
            h *= 0x01000193;
        }
        return h | 1;
    }
}
