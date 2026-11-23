/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.shard;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;

import ch.castleridge.javals.indexing.identifier.IdentifierIndexKind;
import ch.castleridge.javals.indexing.identifier.IdentifierResource;
import ch.castleridge.javals.indexing.index.Index;
import ch.castleridge.javals.indexing.index.InMemoryIndex;
import ch.castleridge.javals.indexing.model.ModuleEntry;
import ch.castleridge.javals.indexing.model.TypeEntry;

/**
 * Coordinating {@link Index}: local store plus N remote {@link IndexServerSession}s.
 *
 * <p>Scanners write only to the local store ({@link #add}, {@link #addAll},
 * {@link #registerIdentifiers}). Sources owned by a remote session are
 * indexed via {@link IndexServerSession#ensureIndexed} and recorded with
 * {@link #assignRemote}; {@link #putSource}/{@link #putResource} then route
 * to that session. Reads merge local + every session with a non-empty
 * interest filter.
 */
public final class FanoutIndex implements Index {

    private final InMemoryIndex local;
    private final Map<String, IndexServerSession> sessionsById;
    private final Map<String, String> sourceOwner = new LinkedHashMap<>(); // sourceUri → session id
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    public FanoutIndex(InMemoryIndex local, Map<String, IndexServerSession> sessionsById) {
        this.local = Objects.requireNonNull(local, "local");
        this.sessionsById = sessionsById == null ? Map.of() : Map.copyOf(sessionsById);
        this.local.addChangedListener(this::notifyListeners);
    }

    public FanoutIndex(IdentifierIndexKind kind, Map<String, IndexServerSession> sessionsById) {
        this(new InMemoryIndex(kind), sessionsById);
    }

    public InMemoryIndex local() {
        return local;
    }

    /** Record that {@code sourceUri} is owned by remote session {@code sessionId}. */
    public synchronized void assignRemote(String sourceUri, String sessionId) {
        if (sourceUri == null || sessionId == null) {
            return;
        }
        if (!sessionsById.containsKey(sessionId)) {
            throw new IllegalArgumentException("unknown session: " + sessionId);
        }
        sourceOwner.put(sourceUri, sessionId);
        syncInterestFilter(sessionId);
    }

    /** Record that {@code sourceUri} is indexed locally (default). */
    public synchronized void assignLocal(String sourceUri) {
        if (sourceUri == null) {
            return;
        }
        String prev = sourceOwner.remove(sourceUri);
        if (prev != null) {
            syncInterestFilter(prev);
        }
    }

    /** Drop ownership bookkeeping for {@code sourceUri} (after delete). */
    public synchronized void unassign(String sourceUri) {
        if (sourceUri == null) {
            return;
        }
        String prev = sourceOwner.remove(sourceUri);
        if (prev != null) {
            syncInterestFilter(prev);
        }
    }

    public synchronized String ownerOf(String sourceUri) {
        return sourceOwner.get(sourceUri);
    }

    private void syncInterestFilter(String sessionId) {
        IndexServerSession session = sessionsById.get(sessionId);
        if (session == null) {
            return;
        }
        Set<String> uris = new LinkedHashSet<>();
        for (Map.Entry<String, String> e : sourceOwner.entrySet()) {
            if (sessionId.equals(e.getValue())) {
                uris.add(e.getKey());
            }
        }
        session.setInterestFilter(uris);
    }

    /** Refresh interest filters for every remote session from current assignments. */
    public synchronized void syncAllInterestFilters() {
        for (String id : sessionsById.keySet()) {
            syncInterestFilter(id);
        }
    }

    @Override
    public void addChangedListener(Runnable listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    private void notifyListeners() {
        for (Runnable r : listeners) {
            r.run();
        }
    }

    @Override
    public Index newEmpty() {
        return local.newEmpty();
    }

    @Override
    public void registerIdentifiers(String sourceUri, String resourcePath,
            Collection<? extends CharSequence> names) {
        local.registerIdentifiers(sourceUri, resourcePath, names);
    }

    @Override
    public List<IdentifierResource> resourcesContaining(String simpleName) {
        List<IdentifierResource> out = new ArrayList<>(local.resourcesContaining(simpleName));
        for (IndexServerSession s : sessionsById.values()) {
            out.addAll(s.resourcesContaining(simpleName));
        }
        return List.copyOf(out);
    }

    @Override
    public boolean supportsResourcesMatching() {
        if (local.supportsResourcesMatching()) {
            return true;
        }
        for (IndexServerSession s : sessionsById.values()) {
            if (s.supportsResourcesMatching()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public List<IdentifierResource> resourcesMatching(String query, int limit) {
        List<IdentifierResource> out = new ArrayList<>(local.resourcesMatching(query, 0));
        for (IndexServerSession s : sessionsById.values()) {
            out.addAll(s.resourcesMatching(query, 0));
        }
        if (limit > 0 && out.size() > limit) {
            return List.copyOf(out.subList(0, limit));
        }
        return List.copyOf(out);
    }

    @Override
    public void forEachIdentifierRegistration(
            BiConsumer<IdentifierResource, Collection<String>> consumer) {
        local.forEachIdentifierRegistration(consumer);
    }

    @Override
    public void add(TypeEntry entry) {
        local.add(entry);
    }

    @Override
    public void addAll(Index other) {
        local.addAll(other);
    }

    @Override
    public void putResource(String sourceUri, String resourcePath, Index replacement) {
        IndexServerSession remote = remoteFor(sourceUri);
        if (remote != null) {
            // Remote sessions own whole sources; resource-level updates stay local
            // only when the source is local. For remote, replace via putSource of
            // a temp index is not exposed — drop+ensure is the IndexService path.
            // Fall through to local no-op owner: ignore remote resource puts.
            return;
        }
        local.putResource(sourceUri, resourcePath, replacement);
    }

    @Override
    public void putSource(String sourceUri, Index replacement) {
        IndexServerSession remote = remoteFor(sourceUri);
        if (remote != null) {
            if (replacement == null || replacement.isEmpty()) {
                remote.dropSource(sourceUri);
                unassign(sourceUri);
            }
            // Non-empty remote replacement is not supported via putSource; use ensureIndexed.
            notifyListeners();
            return;
        }
        local.putSource(sourceUri, replacement);
        if (replacement == null || replacement.isEmpty()) {
            unassign(sourceUri);
        }
    }

    private IndexServerSession remoteFor(String sourceUri) {
        String id;
        synchronized (this) {
            id = sourceOwner.get(sourceUri);
        }
        return id == null ? null : sessionsById.get(id);
    }

    @Override
    public boolean isEmpty() {
        if (!local.isEmpty()) {
            return false;
        }
        for (IndexServerSession s : sessionsById.values()) {
            if (s.entryCount() > 0 || s.moduleCount() > 0) {
                return false;
            }
        }
        return true;
    }

    @Override
    public List<TypeEntry> getAll(String jvmName) {
        List<TypeEntry> out = new ArrayList<>(local.getAll(jvmName));
        for (IndexServerSession s : sessionsById.values()) {
            out.addAll(s.getAll(jvmName));
        }
        return List.copyOf(out);
    }

    @Override
    public boolean contains(String jvmName) {
        if (local.contains(jvmName)) {
            return true;
        }
        for (IndexServerSession s : sessionsById.values()) {
            if (s.contains(jvmName)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean hasPackage(String packageJvm) {
        if (local.hasPackage(packageJvm)) {
            return true;
        }
        for (IndexServerSession s : sessionsById.values()) {
            if (s.hasPackage(packageJvm)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public List<TypeEntry> listPackage(String packageJvm, boolean recurse) {
        List<TypeEntry> out = new ArrayList<>(local.listPackage(packageJvm, recurse));
        for (IndexServerSession s : sessionsById.values()) {
            out.addAll(s.listPackage(packageJvm, recurse));
        }
        return List.copyOf(out);
    }

    @Override
    public List<TypeEntry> searchTypesBySimpleNamePrefix(String prefix, int limit) {
        List<TypeEntry> out = new ArrayList<>(local.searchTypesBySimpleNamePrefix(prefix, 0));
        for (IndexServerSession s : sessionsById.values()) {
            out.addAll(s.searchTypesBySimpleNamePrefix(prefix, 0));
        }
        if (limit > 0 && out.size() > limit) {
            return List.copyOf(out.subList(0, limit));
        }
        return List.copyOf(out);
    }

    @Override
    public Collection<TypeEntry> all() {
        List<TypeEntry> out = new ArrayList<>(local.all());
        for (IndexServerSession s : sessionsById.values()) {
            out.addAll(s.all());
        }
        return List.copyOf(out);
    }

    @Override
    public Collection<TypeEntry> all(BiPredicate<String, String> filter) {
        List<TypeEntry> out = new ArrayList<>(local.all(filter));
        BiPredicate<String, String> f = filter == null ? (a, b) -> true : filter;
        for (IndexServerSession s : sessionsById.values()) {
            for (TypeEntry t : s.all()) {
                String path = switch (t) {
                    case ch.castleridge.javals.indexing.model.SourceTypeEntry src -> src.resourcePath();
                    case ch.castleridge.javals.indexing.model.ClassFileTypeEntry cf -> cf.resourcePath();
                };
                if (f.test(t.sourceUri(), path)) {
                    out.add(t);
                }
            }
        }
        return List.copyOf(out);
    }

    @Override
    public int size() {
        Set<String> names = new LinkedHashSet<>();
        for (TypeEntry t : all()) {
            names.add(t.jvmOwnerName());
        }
        return names.size();
    }

    @Override
    public int entryCount() {
        int n = local.entryCount();
        for (IndexServerSession s : sessionsById.values()) {
            n += s.entryCount();
        }
        return n;
    }

    @Override
    public void addModule(ModuleEntry module) {
        local.addModule(module);
    }

    @Override
    public List<ModuleEntry> getAllModules(String moduleName) {
        List<ModuleEntry> out = new ArrayList<>(local.getAllModules(moduleName));
        for (IndexServerSession s : sessionsById.values()) {
            out.addAll(s.getAllModules(moduleName));
        }
        return List.copyOf(out);
    }

    @Override
    public List<ModuleEntry> allModules() {
        List<ModuleEntry> out = new ArrayList<>(local.allModules());
        for (IndexServerSession s : sessionsById.values()) {
            out.addAll(s.allModules());
        }
        return List.copyOf(out);
    }

    @Override
    public int moduleCount() {
        Set<String> names = new LinkedHashSet<>();
        for (ModuleEntry m : allModules()) {
            names.add(m.name());
        }
        return names.size();
    }

    @Override
    public Set<String> packagesInPackageRoot(String packageRootUri) {
        Set<String> out = new LinkedHashSet<>(local.packagesInPackageRoot(packageRootUri));
        for (IndexServerSession s : sessionsById.values()) {
            out.addAll(s.packagesInPackageRoot(packageRootUri));
        }
        return Set.copyOf(out);
    }

    @Override
    public boolean packageRootDeclares(String packageRootUri, String packageJvm) {
        if (local.packageRootDeclares(packageRootUri, packageJvm)) {
            return true;
        }
        for (IndexServerSession s : sessionsById.values()) {
            if (s.packageRootDeclares(packageRootUri, packageJvm)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Set<String> packageRootsDeclaring(String packageJvm) {
        Set<String> out = new LinkedHashSet<>(local.packageRootsDeclaring(packageJvm));
        for (IndexServerSession s : sessionsById.values()) {
            out.addAll(s.packageRootsDeclaring(packageJvm));
        }
        return Set.copyOf(out);
    }

    @Override
    public List<ModuleEntry> modulesForSourceUri(String sourceUri) {
        IndexServerSession remote = remoteFor(sourceUri);
        if (remote != null) {
            return remote.modulesForSourceUri(sourceUri);
        }
        return local.modulesForSourceUri(sourceUri);
    }
}
