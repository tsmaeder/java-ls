/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.shard;

import java.util.Collection;
import java.util.List;
import java.util.Set;

import ch.castleridge.javals.indexing.identifier.IdentifierResource;
import ch.castleridge.javals.indexing.model.ModuleEntry;
import ch.castleridge.javals.indexing.model.TypeEntry;
import ch.castleridge.javals.indexing.scan.InputSource;

/**
 * One filtered session against an index server. Reads are scoped to the
 * current {@linkplain #setInterestFilter(Set) interest filter}; writes
 * ({@link #ensureIndexed}, {@link #dropSource}) mutate the shared server store.
 */
public interface IndexServerSession extends AutoCloseable {

    /** Replace the set of {@code sourceUri}s this session may observe. */
    void setInterestFilter(Set<String> sourceUris);

    /** Current interest filter (immutable snapshot). */
    Set<String> interestFilter();

    /**
     * Ensure {@code source} is indexed on the server. Skips wipe+scan when the
     * source is already present at a matching size/mtime fingerprint; rescans
     * when missing, fingerprint-changed, or fingerprint unreadable.
     * Does not automatically add the URI to the interest filter.
     */
    void ensureIndexed(InputSource source);

    /** Remove every entry for {@code sourceUri} from the server store. */
    void dropSource(String sourceUri);

    List<TypeEntry> getAll(String jvmName);

    boolean contains(String jvmName);

    boolean hasPackage(String packageJvm);

    List<TypeEntry> listPackage(String packageJvm, boolean recurse);

    List<TypeEntry> searchTypesBySimpleNamePrefix(String prefix, int limit);

    List<IdentifierResource> resourcesContaining(String simpleName);

    boolean supportsResourcesMatching();

    List<IdentifierResource> resourcesMatching(String query, int limit);

    List<ModuleEntry> getAllModules(String moduleName);

    List<ModuleEntry> allModules();

    List<ModuleEntry> modulesForSourceUri(String sourceUri);

    Set<String> packagesInPackageRoot(String packageRootUri);

    boolean packageRootDeclares(String packageRootUri, String packageJvm);

    Set<String> packageRootsDeclaring(String packageJvm);

    Collection<TypeEntry> all();

    int size();

    int entryCount();

    int moduleCount();

    @Override
    void close();
}
