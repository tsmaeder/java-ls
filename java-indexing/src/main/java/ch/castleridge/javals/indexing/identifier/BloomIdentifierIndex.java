/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.identifier;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.BiConsumer;

import ch.castleridge.javals.indexing.bloom.IdentifierBloomFilter;
import ch.castleridge.javals.indexing.model.StringTable;

/**
 * Per-resource {@link IdentifierBloomFilter} store. Candidate lookup scans
 * every live slot; names are discarded after the filter is built.
 */
public final class BloomIdentifierIndex implements IdentifierIndex {

    private final List<Slot> slots = new ArrayList<>();

    @Override
    public IdentifierIndexKind kind() {
        return IdentifierIndexKind.BLOOM;
    }

    @Override
    public void register(String sourceUri, String resourcePath, Collection<? extends CharSequence> names) {
        if (sourceUri == null && resourcePath == null) return;
        Collection<? extends CharSequence> input = names == null ? List.of() : names;
        slots.add(new Slot(
                StringTable.intern(sourceUri),
                StringTable.intern(resourcePath),
                IdentifierBloomFilter.create(input)));
    }

    /** Register a pre-built filter (e.g. restored from the on-disk index cache). */
    public void registerFilter(String sourceUri, String resourcePath, IdentifierBloomFilter filter) {
        if (sourceUri == null && resourcePath == null) return;
        if (filter == null) {
            throw new IllegalArgumentException("filter must not be null");
        }
        slots.add(new Slot(
                StringTable.intern(sourceUri),
                StringTable.intern(resourcePath),
                filter));
    }

    /** Export live bloom slots for persistence. */
    public void forEachFilter(BloomSlotConsumer consumer) {
        if (consumer == null) return;
        for (Slot slot : slots) {
            consumer.accept(
                    StringTable.get(slot.sourceUriId),
                    StringTable.get(slot.resourcePathId),
                    slot.filter);
        }
    }

    @FunctionalInterface
    public interface BloomSlotConsumer {
        void accept(String sourceUri, String resourcePath, IdentifierBloomFilter filter);
    }

    @Override
    public boolean removeResource(String sourceUri, String resourcePath) {
        int sourceUriId = StringTable.intern(sourceUri);
        int pathId = StringTable.intern(resourcePath);
        boolean changed = false;
        for (int i = slots.size() - 1; i >= 0; i--) {
            Slot slot = slots.get(i);
            if (slot.sourceUriId == sourceUriId && slot.resourcePathId == pathId) {
                slots.remove(i);
                changed = true;
            }
        }
        return changed;
    }

    @Override
    public boolean removeSource(String sourceUri) {
        int sourceUriId = StringTable.intern(sourceUri);
        boolean changed = false;
        for (int i = slots.size() - 1; i >= 0; i--) {
            if (slots.get(i).sourceUriId == sourceUriId) {
                slots.remove(i);
                changed = true;
            }
        }
        return changed;
    }

    @Override
    public void addAll(IdentifierIndex other) {
        if (!(other instanceof BloomIdentifierIndex bloom)) {
            throw new IllegalArgumentException("cannot merge " + other.kind() + " into BLOOM");
        }
        for (Slot slot : bloom.slots) {
            slots.add(slot);
        }
    }

    @Override
    public List<IdentifierResource> resourcesContaining(String simpleName) {
        if (simpleName == null || simpleName.isEmpty()) return List.of();
        List<IdentifierResource> out = new ArrayList<>();
        for (Slot slot : slots) {
            if (!slot.filter.mightContain(simpleName)) continue;
            out.add(new IdentifierResource(
                    StringTable.get(slot.sourceUriId),
                    StringTable.get(slot.resourcePathId)));
        }
        return List.copyOf(out);
    }

    @Override
    public List<IdentifierResource> allResources(int limit) {
        int cap = limit <= 0 ? slots.size() : Math.min(slots.size(), limit);
        IdentifierResource[] out = new IdentifierResource[cap];
        for (int i = 0; i < cap; i++) {
            Slot slot = slots.get(i);
            out[i] = new IdentifierResource(
                    StringTable.get(slot.sourceUriId),
                    StringTable.get(slot.resourcePathId));
        }
        return List.of(out);
    }

    @Override
    public void forEachRegistration(BiConsumer<IdentifierResource, Collection<String>> consumer) {
        // Names were discarded when the bloom was built; same-kind merge uses addAll.
    }

    @Override
    public boolean isEmpty() {
        return slots.isEmpty();
    }

    @Override
    public int resourceCount() {
        return slots.size();
    }

    @Override
    public IdentifierIndex copy() {
        BloomIdentifierIndex copy = new BloomIdentifierIndex();
        copy.slots.addAll(slots);
        return copy;
    }

    private record Slot(int sourceUriId, int resourcePathId, IdentifierBloomFilter filter) {}
}
