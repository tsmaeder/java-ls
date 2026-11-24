/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.shard;

import java.util.List;
import java.util.Objects;

/**
 * Reachable index server as advertised to the language server by the process
 * that started the shard (id + endpoint; optional role tags for policies).
 *
 * <p>{@code endpoint} is {@code host:port} for TCP servers, or {@code local:}
 * for in-process {@link LocalIndexServer} bindings used in tests.
 *
 * <p>{@code roles} are policy hints (e.g. {@code maven}, {@code jdk}); one
 * server may advertise several so a single endpoint can match multiple
 * routing keys.
 */
public record IndexServerDescriptor(String id, String endpoint, List<String> roles) {

    public IndexServerDescriptor {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(endpoint, "endpoint");
        if (id.isBlank()) {
            throw new IllegalArgumentException("id must be non-blank");
        }
        if (endpoint.isBlank()) {
            throw new IllegalArgumentException("endpoint must be non-blank");
        }
        if (roles == null) {
            roles = List.of();
        } else {
            roles = List.copyOf(roles);
        }
    }

    public IndexServerDescriptor(String id, String endpoint) {
        this(id, endpoint, List.of());
    }
}
