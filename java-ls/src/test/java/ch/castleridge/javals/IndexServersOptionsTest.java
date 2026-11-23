/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.eclipse.lsp4j.InitializeParams;
import org.junit.jupiter.api.Test;

import ch.castleridge.javals.indexing.shard.DelegationPolicy;
import ch.castleridge.javals.indexing.shard.IndexServerDescriptor;

class IndexServersOptionsTest {

    @Test
    void parsesIndexServersAndPolicy() {
        InitializeParams params = new InitializeParams();
        params.setInitializationOptions(Map.of(
                "delegationPolicy", "maven-jdk",
                "indexServers", List.of(
                        Map.of("id", "maven", "endpoint", "127.0.0.1:9001", "role", "maven"),
                        Map.of("id", "jdk", "endpoint", "127.0.0.1:9002"))));

        List<IndexServerDescriptor> servers = InitializationOptions.indexServers(params);
        assertEquals(2, servers.size());
        assertEquals("maven", servers.get(0).id());
        assertEquals("127.0.0.1:9001", servers.get(0).endpoint());
        assertEquals("maven", servers.get(0).role());

        DelegationPolicy policy = InitializationOptions.delegationPolicy(params);
        assertEquals(
                servers.get(0),
                policy.delegate(
                        "jar:file:///home/u/.m2/repository/a/b/1/b-1.jar!/",
                        servers).orElseThrow());
    }

    @Test
    void absentServersYieldEmptyAndLocalPolicy() {
        InitializeParams params = new InitializeParams();
        params.setInitializationOptions(Map.of());
        assertTrue(InitializationOptions.indexServers(params).isEmpty());
        assertTrue(InitializationOptions.delegationPolicy(params)
                .delegate("jar:file:///x.jar!/", List.of()).isEmpty());
    }
}
