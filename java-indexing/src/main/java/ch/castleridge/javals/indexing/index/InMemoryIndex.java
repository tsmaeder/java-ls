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
package ch.castleridge.javals.indexing.index;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.BiPredicate;
import java.util.function.Supplier;

import ch.castleridge.javals.indexing.identifier.IdentifierIndex;
import ch.castleridge.javals.indexing.identifier.IdentifierIndexKind;
import ch.castleridge.javals.indexing.identifier.IdentifierResource;
import ch.castleridge.javals.indexing.model.LocalStringTable;
import ch.castleridge.javals.indexing.model.ModuleEntry;
import ch.castleridge.javals.indexing.model.ResourceUris;
import ch.castleridge.javals.indexing.model.StringInterner;
import ch.castleridge.javals.indexing.model.StringTable;
import ch.castleridge.javals.indexing.model.TypeEntry;
import ch.castleridge.javals.indexing.model.TypeEntryCodec;

/**
 * Thread-safe in-memory {@link Index} implementation.
 *
 * <p>{@link TypeEntry}s are stored as compact {@code byte[]} blobs produced
 * by {@link TypeEntryCodec}, not as live object graphs. Each blob lives once
 * in an append-only store addressed by a dense artificial ID; secondary
 * indexes ({@code byJvmName}, {@code byPackage}) hold those IDs in compact
 * {@link IntList}s. Decoded records are reconstructed on demand through a
 * fixed-size {@link DecodedTypeCache} keyed by ID.
 *
 * <p>Thread-safety is provided by a single {@link ReentrantReadWriteLock}
 * guarding plain {@link HashMap}s rather than {@code ConcurrentHashMap}.
 * Lookups take the shared read lock, so the many concurrent readers on a
 * hot request path (e.g. a parallel find-references sweep, where each
 * candidate compile hammers {@link #getAll}/{@link #listPackage}) proceed
 * in parallel instead of serializing on one monitor. Indexing happens in
 * batches under the exclusive write lock: a scanner builds a per-source
 * temporary index and merges it wholesale via {@link #addAll(Index)}, so
 * each merge takes the lock exactly once and applies the whole batch under
 * it, avoiding the per-key CAS/bin-lock overhead of
 * {@code ConcurrentHashMap}. Encoding happens before the lock (or was
 * already done in the source index); critical sections only move blob
 * references and remap IDs.
 */
public final class InMemoryIndex implements Index {

    private final ReentrantReadWriteLock rwLock = new ReentrantReadWriteLock();
    private final DecodedTypeCache decodedCache = new DecodedTypeCache();
    private final IdentifierIndexKind identifierKind;
    private final IdentifierIndex identifiers;
    /**
     * String arena for type blobs in this index. Workspace roots use
     * {@link StringInterner#PROCESS}; per-source temps from {@link #newEmpty()}
     * use a {@link LocalStringTable} remapped on {@link #addAll}.
     */
    private final StringInterner strings;

    public InMemoryIndex() {
        this(IdentifierIndexKind.BLOOM);
    }

    public InMemoryIndex(IdentifierIndexKind kind) {
        this(kind, StringInterner.PROCESS);
    }

    private InMemoryIndex(IdentifierIndexKind kind, StringInterner strings) {
        this.identifierKind = kind == null ? IdentifierIndexKind.BLOOM : kind;
        this.identifiers = IdentifierIndex.create(this.identifierKind);
        this.strings = strings == null ? StringInterner.PROCESS : strings;
    }

    public IdentifierIndexKind identifierKind() {
        return identifierKind;
    }

    @Override
    public Index newEmpty() {
        return new InMemoryIndex(identifierKind, new LocalStringTable());
    }

    /** Identifier store for heap walks and diagnostics. */
    public IdentifierIndex identifierIndex() {
        return identifiers;
    }

    /** String arena used by type blobs in this index. */
    public StringInterner stringInterner() {
        return strings;
    }

    /**
     * Dense id→string table when this index uses a {@link LocalStringTable};
     * {@code null} when blobs are process-encoded.
     */
    public List<String> localStrings() {
        return strings instanceof LocalStringTable local ? local.strings() : null;
    }

    /**
     * Run {@code body} under the shared read lock. Read-only lookups use
     * this so they can run concurrently with one another; only a mutation
     * (write lock) excludes them.
     */
    private <T> T read(Supplier<T> body) {
        rwLock.readLock().lock();
        try {
            return body.get();
        } finally {
            rwLock.readLock().unlock();
        }
    }

    /** Canonical type-entry store; index into this array is the artificial ID. */
    private byte[][] typeBlobs = new byte[16][];
    private int typeCount = 0;

    /** JVM name → type IDs. */
    private final Map<String, IntList> byJvmName = new HashMap<>();
    /** Package → type IDs (leaf packages that directly own types only). */
    private final Map<String, IntList> byPackage = new HashMap<>();
    /**
     * {@code (sourceUri, resourcePath)} → type IDs for O(file)
     * removal via {@link #putResource}.
     */
    private final Map<String, IntList> byResource = new HashMap<>();
    /**
     * Every package name that {@link #hasPackage} should accept, including
     * intermediate parents of leaf packages (e.g. {@code java} when only
     * {@code java/lang} has types). Populated at write time so lookups stay O(1).
     */
    private final Set<String> knownPackages = new HashSet<>();
    // Modules are addressed by module name, not by JVM binary name, and
    // duplicates across classpath sources are resolved by classpath
    // ordering at lookup time (mirroring the TypeEntry bucket strategy).
    private final Map<String, List<ModuleEntry>> byModuleName = new HashMap<>();
    /**
     * Package-root URI → known package JVM names (leaf + ancestors) scoped
     * to that root. Additive on remove, matching {@link #knownPackages}.
     */
    private final Map<String, Set<String>> packagesByPackageRoot = new HashMap<>();
    /**
     * Package JVM name → package-root URIs that declare it (leaf or ancestor).
     * Inverse of {@link #packagesByPackageRoot}; additive on remove.
     */
    private final Map<String, Set<String>> packageRootsByPackage = new HashMap<>();
    /** sourceUri → {@link ModuleEntry} buckets (many under one JRT home). */
    private final Map<String, List<ModuleEntry>> modulesBySourceUri = new HashMap<>();
    /** Live (non-tombstoned) type entries; {@link #typeCount} is the ID high-water mark. */
    private int liveTypeCount = 0;
    // Observer list is registered once at startup and notified often; COWAL
    // keeps notify off the index R/W lock.
    private final CopyOnWriteArrayList<Runnable> changedListeners = new CopyOnWriteArrayList<>();

    @Override
    public void addChangedListener(Runnable listener) {
        if (listener == null) return;
        changedListeners.add(listener);
    }

    private void notifyChanged() {
        for (Runnable listener : changedListeners) {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
                // listener failures must not break indexing
            }
        }
    }

    @Override
    public void registerIdentifiers(String sourceUri, String resourcePath,
            Collection<? extends CharSequence> names) {
        if (sourceUri == null && resourcePath == null) return;
        rwLock.writeLock().lock();
        try {
            identifiers.register(sourceUri, resourcePath, names);
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    @Override
    public List<IdentifierResource> resourcesContaining(String simpleName) {
        return read(() -> identifiers.resourcesContaining(simpleName));
    }

    @Override
    public boolean supportsResourcesMatching() {
        return identifiers.supportsResourcesMatching();
    }

    @Override
    public List<IdentifierResource> resourcesMatching(String query, int limit) {
        return read(() -> identifiers.resourcesMatching(query, limit));
    }

    @Override
    public void forEachIdentifierRegistration(
            java.util.function.BiConsumer<IdentifierResource, Collection<String>> consumer) {
        if (consumer == null) return;
        rwLock.readLock().lock();
        try {
            identifiers.forEachRegistration(consumer);
        } finally {
            rwLock.readLock().unlock();
        }
    }

    @Override
    public void add(TypeEntry entry) {
        if (entry == null) return;
        addAll(List.of(entry));
    }

    @Override
    public void addAll(Collection<? extends TypeEntry> entries) {
        if (entries == null || entries.isEmpty()) return;
        // Encode outside the lock: parsing already finished; keep the
        // critical section to blob-pointer moves only.
        List<EncodedType> encoded = new ArrayList<>(entries.size());
        for (TypeEntry entry : entries) {
            if (entry == null) continue;
            String jvm = entry.jvmOwnerName();
            if (Index.isSkippedJvmName(jvm)) continue;
            byte[] blob = TypeEntryCodec.encode(entry, strings);
            encoded.add(new EncodedType(jvm, entry.packageJvm(), blob));
        }
        if (encoded.isEmpty()) return;
        rwLock.writeLock().lock();
        try {
            ensureTypeBlobCapacity(typeCount + encoded.size());
            for (EncodedType e : encoded) {
                appendEncodedTypeLocked(e.jvm, e.pkg, e.blob);
            }
        } finally {
            rwLock.writeLock().unlock();
        }
        notifyChanged();
    }

    /**
     * Bulk-import a cache slice under a single write lock: process-string
     * type blobs, modules, and a same-kind identifier index. Used to load
     * {@code .jix} files directly into the live workspace index.
     */
    public void importCacheSlice(byte[][] blobs, Collection<ModuleEntry> modules,
                                 IdentifierIndex ids) {
        boolean emptyBlobs = blobs == null || blobs.length == 0;
        boolean emptyModules = modules == null || modules.isEmpty();
        boolean emptyIds = ids == null || ids.isEmpty();
        if (emptyBlobs && emptyModules && emptyIds) return;
        if (ids != null && !ids.isEmpty() && ids.kind() != identifierKind) {
            throw new IllegalArgumentException(
                    "identifier kind mismatch: " + ids.kind() + " into " + identifierKind);
        }
        rwLock.writeLock().lock();
        try {
            if (!emptyBlobs) {
                ensureTypeBlobCapacity(typeCount + blobs.length);
                for (byte[] blob : blobs) {
                    if (blob == null) continue;
                    String jvm = peekJvmOwnerName(blob);
                    if (Index.isSkippedJvmName(jvm)) continue;
                    appendEncodedTypeLocked(jvm, packageOf(jvm), blob);
                }
            }
            if (!emptyModules) {
                for (ModuleEntry m : modules) {
                    if (m != null) addModuleLocked(m);
                }
            }
            if (!emptyIds) {
                identifiers.addAll(ids);
            }
        } finally {
            rwLock.writeLock().unlock();
        }
        notifyChanged();
    }

    /**
     * Merge every entry from {@code other} into this index and fire a
     * single change notification. When {@code other} is also an
     * {@link InMemoryIndex}, TypeEntry blobs are moved by reference (no
     * decode/re-encode) under one write-lock acquisition. Other
     * implementations are merged via the public query API.
     */
    @Override
    public void addAll(Index other) {
        if (other == null || other.isEmpty()) return;
        if (other instanceof InMemoryIndex mem) {
            addAllInMemory(mem);
        } else {
            addAllGeneric(other);
        }
    }

    @Override
    public void putResource(String sourceUri, String resourcePath, Index replacement) {
        PreparedReplacement prepared = prepareReplacement(replacement);
        boolean changed;
        rwLock.writeLock().lock();
        try {
            changed = removeResourceLocked(sourceUri, resourcePath);
            changed |= applyPreparedReplacementLocked(prepared);
        } finally {
            rwLock.writeLock().unlock();
        }
        if (changed) notifyChanged();
    }

    @Override
    public void putSource(String sourceUri, Index replacement) {
        PreparedReplacement prepared = prepareReplacement(replacement);
        boolean changed;
        rwLock.writeLock().lock();
        try {
            changed = removeSourceLocked(sourceUri);
            changed |= applyPreparedReplacementLocked(prepared);
        } finally {
            rwLock.writeLock().unlock();
        }
        if (changed) notifyChanged();
    }

    private record PreparedReplacement(
            List<EncodedType> encoded,
            Collection<ModuleEntry> modules,
            IdentifierIndex identifiers) {
        static PreparedReplacement empty(IdentifierIndexKind kind) {
            return new PreparedReplacement(List.of(), List.of(), IdentifierIndex.create(kind));
        }

        boolean isEmpty() {
            return encoded.isEmpty() && modules.isEmpty() && identifiers.isEmpty();
        }
    }

    private PreparedReplacement prepareReplacement(Index replacement) {
        if (replacement == null || replacement.isEmpty()) {
            return PreparedReplacement.empty(identifierKind);
        }
        if (replacement instanceof InMemoryIndex mem) {
            TypeStoreSnapshot snapshot = mem.snapshotTypeStore();
            Collection<ModuleEntry> modules = mem.allModules();
            IdentifierIndex idCopy;
            if (mem.identifierKind == identifierKind) {
                idCopy = mem.identifiers.copy();
            } else {
                idCopy = IdentifierIndex.create(identifierKind);
                mem.forEachIdentifierRegistration((res, names) -> idCopy.register(res.sourceUri(), res.resourcePath(), names));
            }
            List<EncodedType> fromSnap = new ArrayList<>(snapshot.blobs.length);
            byte[][] processBlobs = toProcessBlobs(mem, snapshot.blobs());
            for (byte[] blob : processBlobs) {
                if (blob == null) continue;
                String[] identity = TypeEntryCodec.peekIdentity(blob);
                String jvm = peekJvmOwnerName(blob);
                if (Index.isSkippedJvmName(jvm)) continue;
                fromSnap.add(new EncodedType(jvm, packageOf(jvm), blob,
                        identity[0], identity[1]));
            }
            return new PreparedReplacement(fromSnap, modules, idCopy);
        }
        Collection<TypeEntry> types = replacement.all();
        Collection<ModuleEntry> modules = replacement.allModules();
        IdentifierIndex idCopy = IdentifierIndex.create(identifierKind);
        replacement.forEachIdentifierRegistration((res, names) -> idCopy.register(res.sourceUri(), res.resourcePath(), names));
        List<EncodedType> prepared = new ArrayList<>(types.size());
        for (TypeEntry entry : types) {
            if (entry == null) continue;
            String jvm = entry.jvmOwnerName();
            if (Index.isSkippedJvmName(jvm)) continue;
            byte[] blob = TypeEntryCodec.encode(entry, strings);
            String[] identity = TypeEntryCodec.peekIdentity(blob, strings);
            prepared.add(new EncodedType(jvm, entry.packageJvm(), blob,
                    identity[0], identity[1]));
        }
        return new PreparedReplacement(prepared, modules, idCopy);
    }

    /** Caller must hold the write lock. */
    private boolean applyPreparedReplacementLocked(PreparedReplacement prepared) {
        if (prepared.isEmpty()) return false;
        ensureTypeBlobCapacity(typeCount + prepared.encoded().size());
        for (EncodedType e : prepared.encoded()) {
            appendEncodedTypeLocked(e.jvm, e.pkg, e.blob);
        }
        boolean changed = !prepared.encoded().isEmpty();
        for (ModuleEntry m : prepared.modules()) {
            if (addModuleLocked(m)) changed = true;
        }
        if (!prepared.identifiers().isEmpty()) {
            identifiers.addAll(prepared.identifiers());
            changed = true;
        }
        return changed;
    }

    private void addAllInMemory(InMemoryIndex other) {
        // Snapshot the source outside our lock (each call takes the
        // source's own lock); then apply the whole batch at once.
        TypeStoreSnapshot snapshot = other.snapshotTypeStore();
        Collection<ModuleEntry> modules = other.allModules();
        IdentifierIndex otherIds;
        if (other.identifierKind == identifierKind) {
            otherIds = other.identifiers.copy();
        } else {
            otherIds = IdentifierIndex.create(identifierKind);
            other.forEachIdentifierRegistration((res, names) -> otherIds.register(res.sourceUri(), res.resourcePath(), names));
        }
        byte[][] processBlobs = toProcessBlobs(other, snapshot.blobs());

        rwLock.writeLock().lock();
        try {
            ensureTypeBlobCapacity(typeCount + processBlobs.length);
            knownPackages.addAll(snapshot.knownPackages());
            for (byte[] blob : processBlobs) {
                if (blob == null) continue;
                // Remapped blobs always use the process table, matching this root index.
                String jvm = TypeEntryCodec.peekJvmOwnerName(blob, StringInterner.PROCESS);
                if (Index.isSkippedJvmName(jvm)) continue;
                appendEncodedTypeLocked(jvm, packageOf(jvm), blob);
            }
            for (ModuleEntry m : modules) addModuleLocked(m);
            identifiers.addAll(otherIds);
        } finally {
            rwLock.writeLock().unlock();
        }
        notifyChanged();
    }

    /**
     * Remap {@code blobs} into the process {@link StringTable} when
     * {@code other} used a {@link LocalStringTable}. Process-encoded sources
     * are returned as-is (shared references).
     */
    private static byte[][] toProcessBlobs(InMemoryIndex other, byte[][] blobs) {
        if (blobs == null || blobs.length == 0) {
            return blobs == null ? new byte[0][] : blobs;
        }
        if (!(other.strings instanceof LocalStringTable local)) {
            return blobs;
        }
        int[] idMap = StringTable.internAll(local.strings());
        byte[][] out = new byte[blobs.length][];
        for (int i = 0; i < blobs.length; i++) {
            byte[] blob = blobs[i];
            if (blob == null) continue;
            out[i] = TypeEntryCodec.remapStringIds(blob, idMap, null);
        }
        return out;
    }

    /**
     * Contract-compatible merge for non-{@link InMemoryIndex} engines.
     * Entries are re-encoded on add; modules and identifiers are copied under
     * one write lock so listeners still see a single notification.
     */
    private void addAllGeneric(Index other) {
        Collection<TypeEntry> types = other.all();
        Collection<ModuleEntry> modules = other.allModules();
        IdentifierIndex otherIds = IdentifierIndex.create(identifierKind);
        other.forEachIdentifierRegistration((res, names) -> otherIds.register(res.sourceUri(), res.resourcePath(), names));

        List<EncodedType> encoded = new ArrayList<>(types.size());
        for (TypeEntry entry : types) {
            if (entry == null) continue;
            String jvm = entry.jvmOwnerName();
            if (Index.isSkippedJvmName(jvm)) continue;
            byte[] blob = TypeEntryCodec.encode(entry, strings);
            String[] identity = TypeEntryCodec.peekIdentity(blob, strings);
            encoded.add(new EncodedType(jvm, entry.packageJvm(), blob,
                    identity[0], identity[1]));
        }

        rwLock.writeLock().lock();
        try {
            ensureTypeBlobCapacity(typeCount + encoded.size());
            for (EncodedType e : encoded) {
                appendEncodedTypeLocked(e.jvm, e.pkg, e.blob);
            }
            for (ModuleEntry m : modules) addModuleLocked(m);
            identifiers.addAll(otherIds);
        } finally {
            rwLock.writeLock().unlock();
        }
        notifyChanged();
    }

    private record EncodedType(String jvm, String pkg, byte[] blob, String sourceUri, String resourcePath) {
        EncodedType(String jvm, String pkg, byte[] blob) {
            this(jvm, pkg, blob, null, null);
        }
    }

    /**
     * Consistent shallow snapshot of live type blobs and known package
     * names. Tombstoned slots are omitted so remapped ID indexes stay dense.
     * Blob array elements are shared by reference (no re-encode).
     */
    public TypeStoreSnapshot snapshotTypeStore() {
        return read(() -> {
            byte[][] blobs = new byte[liveTypeCount][];
            int n = 0;
            for (int id = 0; id < typeCount; id++) {
                byte[] blob = typeBlobs[id];
                if (blob == null) continue;
                blobs[n++] = blob;
            }
            if (n != liveTypeCount) {
                blobs = Arrays.copyOf(blobs, n);
            }
            return new TypeStoreSnapshot(blobs, Set.copyOf(knownPackages));
        });
    }

    /**
     * Caller must hold the write lock. Registers {@code packageJvm} and
     * every non-empty slash-separated parent (e.g. {@code a/b/c} →
     * {@code a/b/c}, {@code a/b}, {@code a}).
     */
    private void registerPackageAncestorsLocked(String packageJvm) {
        String pkg = packageJvm;
        while (pkg != null && !pkg.isEmpty()) {
            knownPackages.add(pkg);
            int slash = pkg.lastIndexOf('/');
            pkg = slash < 0 ? "" : pkg.substring(0, slash);
        }
    }

    /**
     * Caller must hold the write lock. Registers {@code packageJvm} and
     * ancestors under {@code packageRootUri} (additive; never pruned).
     */
    private void registerPackagesUnderRootLocked(String packageRootUri, String packageJvm) {
        if (packageRootUri == null) return;
        Set<String> packages = packagesByPackageRoot.computeIfAbsent(
                packageRootUri, k -> new HashSet<>());
        String pkg = packageJvm;
        while (pkg != null && !pkg.isEmpty()) {
            packages.add(pkg);
            packageRootsByPackage.computeIfAbsent(pkg, k -> new HashSet<>()).add(packageRootUri);
            int slash = pkg.lastIndexOf('/');
            pkg = slash < 0 ? "" : pkg.substring(0, slash);
        }
        // Default package: record the empty name so the root is known.
        if (packageJvm == null || packageJvm.isEmpty()) {
            packages.add("");
            packageRootsByPackage.computeIfAbsent("", k -> new HashSet<>()).add(packageRootUri);
        }
    }

    /** Caller must hold the write lock. Appends blob and all secondary indexes. */
    private int appendEncodedTypeLocked(String jvm, String pkg, byte[] blob) {
        int id = appendTypeBlobLocked(blob);
        appendId(byJvmName, jvm, id);
        appendId(byPackage, pkg, id);
        String[] identity = TypeEntryCodec.peekIdentity(blob, strings);
        appendId(byResource, resourceKey(identity[0], identity[1]), id);
        registerPackageAncestorsLocked(pkg);
        String resourceUri = ResourceUris.resolve(identity[0], identity[1]);
        registerPackagesUnderRootLocked(ResourceUris.packageRootUri(resourceUri, pkg), pkg);
        liveTypeCount++;
        return id;
    }

    /**
     * Caller must hold the write lock. Tombstones every type, identifier
     * registration, and module for the resource. Returns {@code true} if
     * anything was removed.
     */
    private boolean removeResourceLocked(String sourceUri, String compactedPath) {
        boolean changed = false;
        String key = resourceKey(sourceUri, compactedPath);
        IntList ids = byResource.remove(key);
        if (tombstoneTypeIdsLocked(ids)) {
            changed = true;
        }
        if (removeModulesForResourceLocked(sourceUri, compactedPath)) {
            changed = true;
        }
        if (identifiers.removeResource(sourceUri, compactedPath)) {
            changed = true;
        }
        return changed;
    }

    /**
     * Caller must hold the write lock. Tombstones every type, identifier
     * registration, and module for {@code sourceUri}. Returns {@code true}
     * if anything was removed.
     */
    private boolean removeSourceLocked(String sourceUri) {
        boolean changed = false;
        String prefix = (sourceUri == null ? "" : sourceUri) + '\0';
        var resources = byResource.entrySet().iterator();
        while (resources.hasNext()) {
            Map.Entry<String, IntList> entry = resources.next();
            if (!entry.getKey().startsWith(prefix)) continue;
            resources.remove();
            if (tombstoneTypeIdsLocked(entry.getValue())) {
                changed = true;
            }
        }
        if (removeModulesForSourceLocked(sourceUri)) {
            changed = true;
        }
        if (identifiers.removeSource(sourceUri)) {
            changed = true;
        }
        return changed;
    }

    /** Caller must hold the write lock. */
    private boolean tombstoneTypeIdsLocked(IntList ids) {
        if (ids == null || ids.isEmpty()) return false;
        for (int i = 0; i < ids.size(); i++) {
            int id = ids.get(i);
            byte[] blob = typeBlobs[id];
            if (blob == null) continue;
            String jvm = peekJvmOwnerName(blob);
            String pkg = packageOf(jvm);
            removeId(byJvmName, jvm, id);
            removeId(byPackage, pkg, id);
            typeBlobs[id] = null;
            liveTypeCount--;
            decodedCache.invalidate(id);
        }
        return true;
    }

    /**
     * Caller must hold the write lock. Drops every module stamped with
     * {@code sourceUri}. Returns {@code true} if any were removed.
     */
    private boolean removeModulesForSourceLocked(String sourceUri) {
        List<ModuleEntry> bucket = modulesBySourceUri.remove(sourceUri);
        if (bucket == null || bucket.isEmpty()) return false;
        for (ModuleEntry module : bucket) {
            List<ModuleEntry> byName = byModuleName.get(module.name());
            if (byName == null) continue;
            byName.remove(module);
            if (byName.isEmpty()) byModuleName.remove(module.name());
        }
        return true;
    }

    /**
     * Caller must hold the write lock. Drops modules whose compacted
     * {@code (sourceUri, resourcePath)} match. Returns {@code true} if any
     * were removed.
     */
    private boolean removeModulesForResourceLocked(String sourceUri, String compactedPath) {
        boolean changed = false;
        var moduleBuckets = byModuleName.entrySet().iterator();
        while (moduleBuckets.hasNext()) {
            Map.Entry<String, List<ModuleEntry>> entry = moduleBuckets.next();
            List<ModuleEntry> bucket = entry.getValue();
            for (int i = bucket.size() - 1; i >= 0; i--) {
                ModuleEntry module = bucket.get(i);
                if (!Objects.equals(sourceUri, module.sourceUri())) continue;
                if (!Objects.equals(compactedPath, module.resourcePath())) continue;
                bucket.remove(i);
                removeModuleFromSourceUriLocked(module);
                changed = true;
            }
            if (bucket.isEmpty()) moduleBuckets.remove();
        }
        return changed;
    }

    /** Caller must hold the write lock. */
    private void removeModuleFromSourceUriLocked(ModuleEntry module) {
        String sourceUri = module.sourceUri();
        List<ModuleEntry> bucket = modulesBySourceUri.get(sourceUri);
        if (bucket == null) return;
        bucket.remove(module);
        if (bucket.isEmpty()) modulesBySourceUri.remove(sourceUri);
    }

    private static String resourceKey(String sourceUri, String compactedPath) {
        return (sourceUri == null ? "" : sourceUri) + '\0'
                + (compactedPath == null ? "" : compactedPath);
    }

    /** Peek jvmOwnerName from the blob prefix (remove / merge / import paths). */
    private String peekJvmOwnerName(byte[] blob) {
        return TypeEntryCodec.peekJvmOwnerName(blob, strings);
    }

    private static String packageOf(String jvmOwnerName) {
        if (jvmOwnerName == null) return "";
        int slash = jvmOwnerName.lastIndexOf('/');
        return slash < 0 ? "" : jvmOwnerName.substring(0, slash);
    }

    /** Caller must hold the write lock. Removes {@code id} from the bucket; drops empty buckets. */
    private static void removeId(Map<String, IntList> map, String key, int id) {
        IntList bucket = map.get(key);
        if (bucket == null) return;
        bucket.removeValue(id);
        if (bucket.isEmpty()) map.remove(key);
    }

    @Override
    public boolean isEmpty() {
        return read(() -> liveTypeCount == 0
                && byModuleName.isEmpty()
                && identifiers.isEmpty());
    }

    /** Caller must hold the write lock. Appends {@code id} to the bucket for {@code key}. */
    private static void appendId(Map<String, IntList> map, String key, int id) {
        map.computeIfAbsent(key, k -> new IntList()).add(id);
    }

    /** Caller must hold the write lock. Appends {@code value} to the bucket for {@code key}. */
    private static <T> void appendBucket(Map<String, List<T>> map, String key, T value) {
        map.computeIfAbsent(key, k -> new ArrayList<>()).add(value);
    }

    /** Caller must hold the write lock. Returns the new artificial ID. */
    private int appendTypeBlobLocked(byte[] blob) {
        ensureTypeBlobCapacity(typeCount + 1);
        int id = typeCount;
        typeBlobs[typeCount++] = blob;
        return id;
    }

    /** Caller must hold the write lock. Grows the store by doubling. */
    private void ensureTypeBlobCapacity(int minCapacity) {
        if (minCapacity <= typeBlobs.length) return;
        int newCap = typeBlobs.length;
        while (newCap < minCapacity) {
            int doubled = newCap << 1;
            if (doubled < 0) {
                newCap = minCapacity;
                break;
            }
            newCap = Math.max(doubled, minCapacity);
        }
        typeBlobs = Arrays.copyOf(typeBlobs, newCap);
    }

    @Override
    public List<TypeEntry> getAll(String jvmName) {
        return read(() -> toList(byJvmName.get(jvmName)));
    }

    @Override
    public boolean contains(String jvmName) {
        return read(() -> {
            IntList bucket = byJvmName.get(jvmName);
            return bucket != null && !bucket.isEmpty();
        });
    }

    @Override
    public boolean hasPackage(String packageJvm) {
        return read(() -> knownPackages.contains(packageJvm));
    }

    @Override
    public List<TypeEntry> listPackage(String packageJvm, boolean recurse) {
        return read(() -> {
            if (recurse) {
                List<TypeEntry> entries = new ArrayList<>();
                String prefix = packageJvm + '/';
                IntList ids = byPackage.get(packageJvm);
                if (ids != null) {
                    addBucketTo(ids, entries);
                }
                for (Map.Entry<String, IntList> entry : byPackage.entrySet()) {
                    String packageName = entry.getKey();
                    if (packageName.startsWith(prefix)) {
                        addBucketTo(entry.getValue(), entries);
                    }
                }
                return entries;
            } else {
                return toList(byPackage.get(packageJvm == null ? "" : packageJvm));
            }
        });
    }

    @Override
    public List<TypeEntry> searchTypesBySimpleNamePrefix(String prefix, int limit) {
        if (prefix == null) return List.of();
        return read(() -> {
            List<TypeEntry> out = new ArrayList<>();
            for (Map.Entry<String, IntList> mapEntry : byJvmName.entrySet()) {
                String jvmOwnerName = mapEntry.getKey();
                if (!simpleNameMatchesPrefix(jvmOwnerName, prefix)) continue;
                IntList ids = mapEntry.getValue();
                for (int i = 0; i < ids.size(); i++) {
                    TypeEntry entry = decode(ids.get(i));
                    if (entry == null) continue;
                    out.add(entry);
                    if (limit > 0 && out.size() >= limit) return out;
                }
            }
            return out;
        });
    }

    /**
     * True when {@code jvmOwnerName} is a top-level type (no {@code $})
     * whose simple name starts with {@code prefix}.
     */
    private static boolean simpleNameMatchesPrefix(String jvmOwnerName, String prefix) {
        if (jvmOwnerName == null || jvmOwnerName.indexOf('$') >= 0) return false;
        int slash = jvmOwnerName.lastIndexOf('/');
        String simpleName = slash < 0 ? jvmOwnerName : jvmOwnerName.substring(slash + 1);
        return simpleName.startsWith(prefix);
    }

    @Override
    public Collection<TypeEntry> all() {
        return all(null);
    }

    @Override
    public Collection<TypeEntry> all(BiPredicate<String, String> filter) {
        return read(() -> {
            if (filter == null) {
                List<TypeEntry> out = new ArrayList<>(liveTypeCount);
                for (int id = 0; id < typeCount; id++) {
                    if (typeBlobs[id] == null) continue;
                    out.add(decode(id));
                }
                return Collections.unmodifiableCollection(out);
            }
            List<TypeEntry> out = new ArrayList<>();
            for (int id = 0; id < typeCount; id++) {
                byte[] blob = typeBlobs[id];
                if (blob == null) continue;
                String[] identity = TypeEntryCodec.peekIdentity(blob, strings);
                if (!filter.test(identity[0], identity[1])) continue;
                out.add(decode(id));
            }
            return Collections.unmodifiableCollection(out);
        });
    }

    @Override
    public int size() {
        return read(byJvmName::size);
    }

    @Override
    public int entryCount() {
        return read(() -> liveTypeCount);
    }

    private static <T> List<T> toImmutableList(List<T> bucket) {
        if (bucket == null || bucket.isEmpty()) return List.of();
        return List.copyOf(bucket);
    }

    private static <T> void addAllTo(List<T> bucket, List<T> out) {
        if (bucket != null) out.addAll(bucket);
    }

    /** Caller must hold a lock. */
    private TypeEntry decode(int id) {
        byte[] blob = typeBlobs[id];
        if (blob == null) return null;
        return decodedCache.get(id, blob, strings);
    }

    private List<TypeEntry> toList(IntList bucket) {
        if (bucket == null || bucket.isEmpty()) return List.of();
        List<TypeEntry> decoded = new ArrayList<>(bucket.size());
        for (int i = 0; i < bucket.size(); i++) {
            TypeEntry entry = decode(bucket.get(i));
            if (entry != null) decoded.add(entry);
        }
        return List.copyOf(decoded);
    }

    private void addBucketTo(IntList bucket, List<TypeEntry> out) {
        if (bucket == null) return;
        for (int i = 0; i < bucket.size(); i++) {
            TypeEntry entry = decode(bucket.get(i));
            if (entry != null) out.add(entry);
        }
    }

    @Override
    public void addModule(ModuleEntry module) {
        if (module == null) return;
        rwLock.writeLock().lock();
        try {
            addModuleLocked(module);
        } finally {
            rwLock.writeLock().unlock();
        }
        notifyChanged();
    }

    /** Caller must hold the write lock. */
    private boolean addModuleLocked(ModuleEntry module) {
        if (module == null) return false;
        String name = module.name();
        appendBucket(byModuleName, name, module);
        appendBucket(modulesBySourceUri, module.sourceUri(), module);
        return true;
    }

    @Override
    public List<ModuleEntry> getAllModules(String moduleName) {
        return read(() -> toImmutableList(byModuleName.get(moduleName)));
    }

    @Override
    public List<ModuleEntry> allModules() {
        return read(() -> {
            List<ModuleEntry> out = new ArrayList<>();
            for (List<ModuleEntry> bucket : byModuleName.values()) {
                addAllTo(bucket, out);
            }
            return Collections.unmodifiableList(out);
        });
    }

    @Override
    public int moduleCount() {
        return read(byModuleName::size);
    }

    @Override
    public Set<String> packagesInPackageRoot(String packageRootUri) {
        return read(() -> {
            Set<String> packages = packagesByPackageRoot.get(packageRootUri);
            if (packages == null || packages.isEmpty()) return Set.of();
            return Set.copyOf(packages);
        });
    }

    @Override
    public boolean packageRootDeclares(String packageRootUri, String packageJvm) {
        String pkg = packageJvm == null ? "" : packageJvm;
        return read(() -> {
            Set<String> packages = packagesByPackageRoot.get(packageRootUri);
            return packages != null && packages.contains(pkg);
        });
    }

    @Override
    public Set<String> packageRootsDeclaring(String packageJvm) {
        String pkg = packageJvm == null ? "" : packageJvm;
        return read(() -> {
            Set<String> roots = packageRootsByPackage.get(pkg);
            if (roots == null || roots.isEmpty()) return Set.of();
            return Set.copyOf(roots);
        });
    }

    @Override
    public List<ModuleEntry> modulesForSourceUri(String sourceUri) {
        return read(() -> toImmutableList(modulesBySourceUri.get(sourceUri)));
    }

    /** Snapshot of live canonical blobs and known packages. */
    public record TypeStoreSnapshot(
            byte[][] blobs,
            Set<String> knownPackages) {}
}
