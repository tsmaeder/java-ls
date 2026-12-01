/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.cache;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import ch.castleridge.javals.indexing.model.StringInterner;

/**
 * Append-only string arena for a single {@code .jix} file. Id {@code 0} is
 * {@code null}; ids are dense from 1.
 */
final class FileLocalStringTable implements StringInterner {

    private final Map<String, Integer> toId = new HashMap<>();
    private final List<String> byId = new ArrayList<>();

    FileLocalStringTable() {
        byId.add(null); // id 0
    }

    @Override
    public int intern(String s) {
        if (s == null) return 0;
        Integer existing = toId.get(s);
        if (existing != null) return existing;
        int id = byId.size();
        byId.add(s);
        toId.put(s, id);
        return id;
    }

    @Override
    public String get(int id) {
        if (id <= 0 || id >= byId.size()) return null;
        return byId.get(id);
    }

    int size() {
        return byId.size();
    }

    /** Strings with index = id (index 0 is null). */
    List<String> strings() {
        return Collections.unmodifiableList(byId);
    }

    static FileLocalStringTable fromStrings(List<String> strings) {
        FileLocalStringTable table = new FileLocalStringTable();
        if (strings == null || strings.isEmpty()) {
            return table;
        }
        // strings[0] should be null; rebuild from 1..n
        for (int i = 1; i < strings.size(); i++) {
            String s = strings.get(i);
            if (s == null) {
                // Keep dense ids even if a slot is unexpectedly null.
                table.byId.add(null);
                continue;
            }
            table.toId.put(s, table.byId.size());
            table.byId.add(s);
        }
        return table;
    }
}
