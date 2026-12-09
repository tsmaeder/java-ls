/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.cache;

import java.util.List;

import ch.castleridge.javals.indexing.model.LocalStringTable;
import ch.castleridge.javals.indexing.model.StringInterner;

/**
 * Package-local alias for {@link LocalStringTable} used by {@code .jix}
 * encode/decode. Kept so cache code can stay package-private about the
 * concrete arena type while sharing the model implementation.
 */
final class FileLocalStringTable implements StringInterner {

    private final LocalStringTable delegate;

    FileLocalStringTable() {
        this.delegate = new LocalStringTable();
    }

    private FileLocalStringTable(LocalStringTable delegate) {
        this.delegate = delegate;
    }

    @Override
    public int intern(String s) {
        return delegate.intern(s);
    }

    @Override
    public String get(int id) {
        return delegate.get(id);
    }

    int size() {
        return delegate.size();
    }

    List<String> strings() {
        return delegate.strings();
    }

    static FileLocalStringTable fromStrings(List<String> strings) {
        return new FileLocalStringTable(LocalStringTable.fromStrings(strings));
    }

    LocalStringTable unwrap() {
        return delegate;
    }
}
