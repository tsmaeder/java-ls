/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.identifier;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

import ch.castleridge.javals.indexing.model.StringTable;
import java.util.Collections;

/**
 * Exact inverted index: interned simple name → resource slot ids, with a
 * forward name-id list per resource so removals stay correct.
 */
final class InvertedIdentifierIndex implements IdentifierIndex {

    private ResourceSlot[] resources = new ResourceSlot[16];
    private int resourceCount = 0;
    private int liveResourceCount = 0;
    /** nameId → resource slot ids */
    private final Map<Integer, IntBag> postings = new HashMap<>();

    @Override
    public IdentifierIndexKind kind() {
        return IdentifierIndexKind.INVERTED;
    }

    @Override
    public void register(String sourceUri, String resourcePath, Collection<? extends CharSequence> names) {
        if (sourceUri == null && resourcePath == null) return;
        Collection<? extends CharSequence> input = names == null ? List.of() : names;
        Set<Integer> unique = new HashSet<>();
        for (CharSequence name : input) {
            if (name == null || name.isEmpty()) continue;
            unique.add(StringTable.intern(name.toString()));
        }
        int[] nameIds = new int[unique.size()];
        int n = 0;
        for (int id : unique) {
            nameIds[n++] = id;
        }
        ensureResourceCapacity(resourceCount + 1);
        int slotId = resourceCount;
        resources[resourceCount++] = new ResourceSlot(
                StringTable.intern(sourceUri),
                StringTable.intern(resourcePath),
                nameIds);
        liveResourceCount++;
        for (int nameId : nameIds) {
            postings.computeIfAbsent(nameId, k -> new IntBag()).add(slotId);
        }
    }

    @Override
    public boolean removeResource(String sourceUri, String resourcePath) {
        int sourceUriId = StringTable.intern(sourceUri);
        int pathId = StringTable.intern(resourcePath);
        boolean changed = false;
        for (int id = 0; id < resourceCount; id++) {
            ResourceSlot slot = resources[id];
            if (slot == null) continue;
            if (slot.sourceUriId != sourceUriId || slot.resourcePathId != pathId) continue;
            tombstone(id);
            changed = true;
        }
        return changed;
    }

    @Override
    public boolean removeSource(String sourceUri) {
        int sourceUriId = StringTable.intern(sourceUri);
        boolean changed = false;
        for (int id = 0; id < resourceCount; id++) {
            ResourceSlot slot = resources[id];
            if (slot == null) continue;
            if (slot.sourceUriId != sourceUriId) continue;
            tombstone(id);
            changed = true;
        }
        return changed;
    }

    private void tombstone(int slotId) {
        ResourceSlot slot = resources[slotId];
        if (slot == null) return;
        for (int nameId : slot.nameIds) {
            IntBag bucket = postings.get(nameId);
            if (bucket == null) continue;
            bucket.removeValue(slotId);
            if (bucket.isEmpty()) postings.remove(nameId);
        }
        resources[slotId] = null;
        liveResourceCount--;
    }

    @Override
    public void addAll(IdentifierIndex other) {
        if (!(other instanceof InvertedIdentifierIndex inv)) {
            throw new IllegalArgumentException("cannot merge " + other.kind() + " into INVERTED");
        }
        for (int i = 0; i < inv.resourceCount; i++) {
            ResourceSlot slot = inv.resources[i];
            if (slot == null) continue;
            ensureResourceCapacity(resourceCount + 1);
            int slotId = resourceCount;
            int[] nameIds = Arrays.copyOf(slot.nameIds, slot.nameIds.length);
            resources[resourceCount++] = new ResourceSlot(slot.sourceUriId, slot.resourcePathId, nameIds);
            liveResourceCount++;
            for (int nameId : nameIds) {
                postings.computeIfAbsent(nameId, k -> new IntBag()).add(slotId);
            }
        }
    }

    @Override
    public List<IdentifierResource> resourcesContaining(String simpleName) {
        if (simpleName == null || simpleName.isEmpty()) return List.of();
        int nameId = StringTable.intern(simpleName);
        IntBag bucket = postings.get(nameId);
        if (bucket == null || bucket.isEmpty()) return List.of();
        List<IdentifierResource> out = new ArrayList<>(bucket.size());
        for (int i = 0; i < bucket.size(); i++) {
            ResourceSlot slot = resources[bucket.get(i)];
            if (slot == null) continue;
            out.add(new IdentifierResource(
                    StringTable.get(slot.sourceUriId),
                    StringTable.get(slot.resourcePathId)));
        }
        return Collections.unmodifiableList(out);
    }

    @Override
    public boolean supportsResourcesMatching() {
        return true;
    }

    @Override
    public List<IdentifierResource> resourcesMatching(String query, int limit) {
        if (query == null || query.isBlank()) {
            return allResources(limit);
        }
        // Linked set of slot ids so each resource appears once.
        Set<Integer> slotIds = new HashSet<>();
        List<IdentifierResource> out = new ArrayList<>();
        for (Map.Entry<Integer, IntBag> entry : postings.entrySet()) {
            String name = StringTable.get(entry.getKey());
            if (name == null || !IdentifierNameMatcher.matches(query, name)) continue;
            IntBag bucket = entry.getValue();
            if (bucket == null) continue;
            for (int i = 0; i < bucket.size(); i++) {
                int slotId = bucket.get(i);
                if (!slotIds.add(slotId)) continue;
                ResourceSlot slot = resources[slotId];
                if (slot == null) continue;
                out.add(new IdentifierResource(
                        StringTable.get(slot.sourceUriId),
                        StringTable.get(slot.resourcePathId)));
                if (limit > 0 && out.size() >= limit) {
                    return Collections.unmodifiableList(out);
                }
            }
        }
        return Collections.unmodifiableList(out);
    }

    @Override
    public List<IdentifierResource> allResources(int limit) {
        limit = limit <= 0 ? liveResourceCount : Math.min(liveResourceCount, limit);
        List<IdentifierResource> out = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            ResourceSlot slot = resources[i];
            if (slot == null) continue;
            out.add(new IdentifierResource(StringTable.get(slot.sourceUriId), StringTable.get(slot.resourcePathId)));
        }
        return Collections.unmodifiableList(out);
    }

    @Override
    public void forEachRegistration(BiConsumer<IdentifierResource, Collection<String>> consumer) {
        for (int i = 0; i < resourceCount; i++) {
            ResourceSlot slot = resources[i];
            if (slot == null) continue;
            List<String> names = new ArrayList<>(slot.nameIds.length);
            for (int nameId : slot.nameIds) {
                String name = StringTable.get(nameId);
                if (name != null) names.add(name);
            }
            consumer.accept(
                    new IdentifierResource(
                            StringTable.get(slot.sourceUriId),
                            StringTable.get(slot.resourcePathId)),
                    names);
        }
    }

    @Override
    public boolean isEmpty() {
        return liveResourceCount == 0;
    }

    @Override
    public int resourceCount() {
        return liveResourceCount;
    }

    @Override
    public IdentifierIndex copy() {
        InvertedIdentifierIndex copy = new InvertedIdentifierIndex();
        copy.addAll(this);
        return copy;
    }

    private void ensureResourceCapacity(int minCapacity) {
        if (minCapacity <= resources.length) return;
        int newCap = resources.length;
        while (newCap < minCapacity) {
            int doubled = newCap << 1;
            if (doubled < 0) {
                newCap = minCapacity;
                break;
            }
            newCap = Math.max(doubled, minCapacity);
        }
        resources = Arrays.copyOf(resources, newCap);
    }

    private record ResourceSlot(int sourceUriId, int resourcePathId, int[] nameIds) {}

    /** Package-local growable int list for postings. */
    private static final class IntBag {
        private int[] data = new int[2];
        private int size;

        int size() {
            return size;
        }

        boolean isEmpty() {
            return size == 0;
        }

        int get(int index) {
            return data[index];
        }

        void add(int value) {
            if (size == data.length) {
                data = Arrays.copyOf(data, data.length << 1);
            }
            data[size++] = value;
        }

        void removeValue(int value) {
            for (int i = 0; i < size; i++) {
                if (data[i] == value) {
                    data[i] = data[size - 1];
                    size--;
                    return;
                }
            }
        }
    }
}
