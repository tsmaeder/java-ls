/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.shard;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Pure routing: given a {@code sourceUri} and the configured servers, pick at
 * most one owner (empty means index locally).
 */
@FunctionalInterface
public interface DelegationPolicy {

    /** Always index in-process (default when no shards are configured). */
    DelegationPolicy LOCAL_ONLY = (sourceUri, servers) -> Optional.empty();

    Optional<IndexServerDescriptor> delegate(String sourceUri, List<IndexServerDescriptor> servers);

    /**
     * Named built-ins selected from initialization options.
     *
     * <ul>
     *   <li>{@code local} — {@link #LOCAL_ONLY}
     *   <li>{@code maven-jdk} — jars under a Maven repo path → server with
     *       id/role {@code maven}; {@code jrt:} / JDK home → {@code jdk}
     *       (one descriptor may list both roles)
     * </ul>
     */
    static DelegationPolicy named(String name) {
        if (name == null || name.isBlank()) {
            return LOCAL_ONLY;
        }
        return switch (name.trim().toLowerCase(Locale.ROOT)) {
            case "local" -> LOCAL_ONLY;
            case "maven-jdk", "maven_jdk" -> mavenAndJdk();
            default -> LOCAL_ONLY;
        };
    }

    /**
     * Route Maven-repository jars to the server with id or a role {@code maven},
     * and JRT / JDK homes to {@code jdk}. One descriptor may advertise both
     * roles. Everything else stays local.
     */
    static DelegationPolicy mavenAndJdk() {
        return (sourceUri, servers) -> {
            if (sourceUri == null || servers == null || servers.isEmpty()) {
                return Optional.empty();
            }
            if (isJdkSource(sourceUri)) {
                return findServer(servers, "jdk");
            }
            if (isMavenJarSource(sourceUri)) {
                return findServer(servers, "maven");
            }
            return Optional.empty();
        };
    }

    private static Optional<IndexServerDescriptor> findServer(
            List<IndexServerDescriptor> servers, String key) {
        String needle = key.toLowerCase(Locale.ROOT);
        for (IndexServerDescriptor d : servers) {
            if (needle.equals(d.id().toLowerCase(Locale.ROOT))) {
                return Optional.of(d);
            }
            for (String role : d.roles()) {
                if (role != null && needle.equals(role.toLowerCase(Locale.ROOT))) {
                    return Optional.of(d);
                }
            }
        }
        return Optional.empty();
    }

    private static boolean isJdkSource(String sourceUri) {
        String u = sourceUri.toLowerCase(Locale.ROOT);
        return u.startsWith("jrt:")
                || u.contains("/jrts/")
                || u.contains("java.home")
                || looksLikeJdkHome(sourceUri);
    }

    private static boolean looksLikeJdkHome(String sourceUri) {
        try {
            URI uri = URI.create(sourceUri);
            String path = uri.getPath();
            if (path == null || path.isBlank()) {
                return false;
            }
            String lower = path.toLowerCase(Locale.ROOT);
            return lower.contains("/jdk") || lower.contains("/jre")
                    || lower.endsWith("/lib/modules")
                    || Path.of(path).getFileName() != null
                            && Path.of(path).getFileName().toString().toLowerCase(Locale.ROOT)
                                    .startsWith("jdk");
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean isMavenJarSource(String sourceUri) {
        String u = sourceUri.toLowerCase(Locale.ROOT);
        if (!u.startsWith("jar:") && !u.contains(".jar")) {
            return false;
        }
        return u.contains("/.m2/repository/")
                || u.contains("/.m2\\repository\\")
                || u.contains("/repository/http")
                || u.contains("/maven/repository/");
    }
}
