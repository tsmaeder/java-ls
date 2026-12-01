/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.model;

/**
 * Pluggable string↔id arena for {@link TypeEntryCodec} so the same wire
 * layout can target the process-wide {@link StringTable} or a file-local
 * table when persisting index slices.
 *
 * <p>Id {@code 0} is reserved for {@code null}.
 */
public interface StringInterner {

    int intern(String s);

    String get(int id);

    /** Process-wide {@link StringTable} adapter. */
    StringInterner PROCESS = new StringInterner() {
        @Override
        public int intern(String s) {
            return StringTable.intern(s);
        }

        @Override
        public String get(int id) {
            return StringTable.get(id);
        }
    };
}
