/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.shard;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import ch.castleridge.javals.indexing.identifier.IdentifierResource;
import ch.castleridge.javals.indexing.index.InMemoryIndex;
import ch.castleridge.javals.indexing.model.ModuleEntry;
import ch.castleridge.javals.indexing.model.TypeEntry;
import ch.castleridge.javals.indexing.scan.InputSource;

/**
 * Filtered session over a {@link LocalIndexServer}'s shared index.
 */
final class LocalIndexServerSession implements IndexServerSession {

    private final LocalIndexServer server;
    private volatile Set<String> interest = Set.of();
    private volatile boolean closed;

    LocalIndexServerSession(LocalIndexServer server) {
        this.server = server;
    }

    @Override
    public void setInterestFilter(Set<String> sourceUris) {
        checkOpen();
        if (sourceUris == null || sourceUris.isEmpty()) {
            interest = Set.of();
            return;
        }
        interest = Set.copyOf(sourceUris);
    }

    @Override
    public Set<String> interestFilter() {
        return interest;
    }

    @Override
    public void ensureIndexed(InputSource source) {
        checkOpen();
        LocalIndexServer.requireNonNullSource(source);
        server.lock();
        try {
            server.ensureIndexedLocked(source);
        } finally {
            server.unlock();
        }
    }

    @Override
    public void dropSource(String sourceUri) {
        checkOpen();
        server.lock();
        try {
            server.dropSourceLocked(sourceUri);
        } finally {
            server.unlock();
        }
        Set<String> current = interest;
        if (current.contains(sourceUri)) {
            Set<String> next = new LinkedHashSet<>(current);
            next.remove(sourceUri);
            interest = Set.copyOf(next);
        }
    }

    @Override
    public List<TypeEntry> getAll(String jvmName) {
        return filterTypes(index().getAll(jvmName));
    }

    @Override
    public boolean contains(String jvmName) {
        return !getAll(jvmName).isEmpty();
    }

    @Override
    public boolean hasPackage(String packageJvm) {
        if (packageJvm == null || interest.isEmpty()) {
            return false;
        }
        for (TypeEntry t : all()) {
            String pkg = t.packageJvm();
            if (pkg == null) {
                continue;
            }
            if (pkg.equals(packageJvm) || pkg.startsWith(packageJvm + "/")) {
                return true;
            }
        }
        return false;
    }

    @Override
    public List<TypeEntry> listPackage(String packageJvm, boolean recurse) {
        return filterTypes(index().listPackage(packageJvm, recurse));
    }

    @Override
    public List<TypeEntry> searchTypesBySimpleNamePrefix(String prefix, int limit) {
        List<TypeEntry> hits = filterTypes(index().searchTypesBySimpleNamePrefix(prefix, 0));
        if (limit <= 0 || hits.size() <= limit) {
            return hits;
        }
        return List.copyOf(hits.subList(0, limit));
    }

    @Override
    public List<IdentifierResource> resourcesContaining(String simpleName) {
        return filterResources(index().resourcesContaining(simpleName));
    }

    @Override
    public boolean supportsResourcesMatching() {
        return index().supportsResourcesMatching();
    }

    @Override
    public List<IdentifierResource> resourcesMatching(String query, int limit) {
        List<IdentifierResource> hits = filterResources(index().resourcesMatching(query, 0));
        if (limit <= 0 || hits.size() <= limit) {
            return hits;
        }
        return List.copyOf(hits.subList(0, limit));
    }

    @Override
    public List<ModuleEntry> getAllModules(String moduleName) {
        return filterModules(index().getAllModules(moduleName));
    }

    @Override
    public List<ModuleEntry> allModules() {
        return filterModules(index().allModules());
    }

    @Override
    public List<ModuleEntry> modulesForSourceUri(String sourceUri) {
        if (!interested(sourceUri)) {
            return List.of();
        }
        return index().modulesForSourceUri(sourceUri);
    }

    @Override
    public Set<String> packagesInPackageRoot(String packageRootUri) {
        // Package roots are derived from resource URIs; only report when some
        // interested source contributes types under that root.
        Set<String> interested = interest;
        if (interested.isEmpty()) {
            return Set.of();
        }
        boolean any = false;
        for (TypeEntry t : index().all((src, path) -> interested.contains(src))) {
            if (packageRootUri != null
                    && ch.castleridge.javals.indexing.model.ResourceUris
                            .packageRootUri(t.resourceUri(), t.packageJvm())
                            .equals(packageRootUri)) {
                any = true;
                break;
            }
        }
        if (!any) {
            // Still ask the index — root may be known via modules.
            for (ModuleEntry m : index().allModules()) {
                if (interested.contains(m.sourceUri())
                        && packageRootUri != null
                        && packageRootUri.equals(m.packageRootUri())) {
                    any = true;
                    break;
                }
            }
        }
        return any ? index().packagesInPackageRoot(packageRootUri) : Set.of();
    }

    @Override
    public boolean packageRootDeclares(String packageRootUri, String packageJvm) {
        return packagesInPackageRoot(packageRootUri).contains(packageJvm);
    }

    @Override
    public Set<String> packageRootsDeclaring(String packageJvm) {
        Set<String> roots = index().packageRootsDeclaring(packageJvm);
        if (roots.isEmpty() || interest.isEmpty()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String root : roots) {
            if (!packagesInPackageRoot(root).isEmpty()) {
                out.add(root);
            }
        }
        return Set.copyOf(out);
    }

    @Override
    public Collection<TypeEntry> all() {
        Set<String> interested = interest;
        if (interested.isEmpty()) {
            return List.of();
        }
        return index().all((src, path) -> interested.contains(src));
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
        return all().size();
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
    public void close() {
        closed = true;
    }

    private InMemoryIndex index() {
        checkOpen();
        return server.index();
    }

    private boolean interested(String sourceUri) {
        return sourceUri != null && interest.contains(sourceUri);
    }

    private List<TypeEntry> filterTypes(List<TypeEntry> entries) {
        if (entries == null || entries.isEmpty() || interest.isEmpty()) {
            return List.of();
        }
        Set<String> interested = interest;
        List<TypeEntry> out = new ArrayList<>(entries.size());
        for (TypeEntry e : entries) {
            if (e != null && interested.contains(e.sourceUri())) {
                out.add(e);
            }
        }
        return List.copyOf(out);
    }

    private List<ModuleEntry> filterModules(List<ModuleEntry> entries) {
        if (entries == null || entries.isEmpty() || interest.isEmpty()) {
            return List.of();
        }
        Set<String> interested = interest;
        List<ModuleEntry> out = new ArrayList<>(entries.size());
        for (ModuleEntry e : entries) {
            if (e != null && interested.contains(e.sourceUri())) {
                out.add(e);
            }
        }
        return List.copyOf(out);
    }

    private List<IdentifierResource> filterResources(List<IdentifierResource> entries) {
        if (entries == null || entries.isEmpty() || interest.isEmpty()) {
            return List.of();
        }
        Set<String> interested = interest;
        List<IdentifierResource> out = new ArrayList<>(entries.size());
        for (IdentifierResource e : entries) {
            if (e != null && interested.contains(e.sourceUri())) {
                out.add(e);
            }
        }
        return List.copyOf(out);
    }

    private void checkOpen() {
        if (closed) {
            throw new IllegalStateException("IndexServerSession is closed");
        }
    }
}
