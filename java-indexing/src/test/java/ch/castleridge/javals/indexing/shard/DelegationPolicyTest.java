/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.shard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class DelegationPolicyTest {

    @Test
    void mavenJdkRoutesByUriShape() {
        IndexServerDescriptor maven = new IndexServerDescriptor(
                "maven", "127.0.0.1:1", List.of("maven"));
        IndexServerDescriptor jdk = new IndexServerDescriptor(
                "jdk", "127.0.0.1:2", List.of("jdk"));
        List<IndexServerDescriptor> servers = List.of(maven, jdk);
        DelegationPolicy policy = DelegationPolicy.mavenAndJdk();

        assertEquals(maven, policy.delegate(
                "jar:file:///Users/me/.m2/repository/com/foo/bar/1.0/bar-1.0.jar!/",
                servers).orElseThrow());
        assertEquals(jdk, policy.delegate(
                "jdk:///usr/lib/jvm/jdk-21!/",
                servers).orElseThrow());
        assertTrue(policy.delegate("file:///workspace/src/", servers).isEmpty());
    }

    @Test
    void mavenJdkRoutesBothRolesOnOneServer() {
        IndexServerDescriptor shared = new IndexServerDescriptor(
                "shared", "127.0.0.1:1", List.of("maven", "jdk"));
        List<IndexServerDescriptor> servers = List.of(shared);
        DelegationPolicy policy = DelegationPolicy.mavenAndJdk();

        assertEquals(shared, policy.delegate(
                "jar:file:///Users/me/.m2/repository/com/foo/bar/1.0/bar-1.0.jar!/",
                servers).orElseThrow());
        assertEquals(shared, policy.delegate(
                "jrt:/",
                servers).orElseThrow());
    }

    @Test
    void localOnlyNeverDelegates() {
        List<IndexServerDescriptor> servers = List.of(
                new IndexServerDescriptor("maven", "127.0.0.1:1"));
        assertTrue(DelegationPolicy.LOCAL_ONLY.delegate(
                "jar:file:///Users/me/.m2/repository/x.jar!/", servers).isEmpty());
    }
}
