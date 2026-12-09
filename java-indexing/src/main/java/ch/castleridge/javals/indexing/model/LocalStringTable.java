/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Append-only string arena for a single index slice or {@code .jix} file.
 * Id {@code 0} is {@code null}; ids are dense from 1.
 *
 * <p>Thread-safe for concurrent {@link #intern} (Scanner temp indexes are
 * shared across ForkJoin workers). Prefer this over the process-wide
 * {@link StringTable} while encoding a per-source temp index, then
 * {@link StringTable#internAll} + {@link TypeEntryCodec#remapStringIds} on merge.
 */
public final class LocalStringTable implements StringInterner {

    private final ConcurrentHashMap<String, Integer> toId = new ConcurrentHashMap<>();
    private final Object lock = new Object();
    private String[] byId = new String[256];
    /** Next id to allocate; starts at 1 because 0 means null. */
    private int nextId = 1;

    public LocalStringTable() {
        byId[0] = null;
    }

    @Override
    public int intern(String s) {
        if (s == null) return 0;
        Integer existing = toId.get(s);
        if (existing != null) return existing;
        synchronized (lock) {
            existing = toId.get(s);
            if (existing != null) return existing;
            int id = nextId++;
            if (id >= byId.length) {
                int newCap = byId.length << 1;
                if (newCap <= id) {
                    newCap = id + 1;
                }
                byId = java.util.Arrays.copyOf(byId, newCap);
            }
            byId[id] = s;
            toId.put(s, id);
            return id;
        }
    }

    @Override
    public String get(int id) {
        if (id <= 0) return null;
        synchronized (lock) {
            if (id >= nextId) return null;
            return byId[id];
        }
    }

    /** Number of slots including id 0 ({@code null}). */
    public int size() {
        synchronized (lock) {
            return nextId;
        }
    }

    /** Strings with index = id (index 0 is null). */
    public List<String> strings() {
        synchronized (lock) {
            List<String> out = new ArrayList<>(nextId);
            for (int i = 0; i < nextId; i++) {
                out.add(byId[i]);
            }
            return Collections.unmodifiableList(out);
        }
    }

    /** Rebuild from a dense id→string list (index 0 ignored / null). */
    public static LocalStringTable fromStrings(List<String> strings) {
        LocalStringTable table = new LocalStringTable();
        if (strings == null || strings.isEmpty()) {
            return table;
        }
        synchronized (table.lock) {
            for (int i = 1; i < strings.size(); i++) {
                String s = strings.get(i);
                int id = table.nextId++;
                if (id >= table.byId.length) {
                    table.byId = java.util.Arrays.copyOf(table.byId, Math.max(table.byId.length << 1, id + 1));
                }
                table.byId[id] = s;
                if (s != null) {
                    table.toId.put(s, id);
                }
            }
        }
        return table;
    }
}
