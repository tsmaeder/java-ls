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
package ch.castleridge.javals.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.TypeHierarchyItem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import ch.castleridge.javals.analysis.ecj.EcjDietSources;
import ch.castleridge.javals.analysis.ecj.EcjWorkspaceCompiler;
import ch.castleridge.javals.analysis.javac.JavacDietSources;
import ch.castleridge.javals.analysis.javac.JavacWorkspaceCompiler;
import ch.castleridge.javals.classpath.ClasspathOrder;
import ch.castleridge.javals.classpath.UriClasspathEntry;
import ch.castleridge.javals.indexing.index.InMemoryIndex;
import ch.castleridge.javals.indexing.scan.JrtInput;
import ch.castleridge.javals.indexing.scan.Scanner;
import ch.castleridge.javals.indexing.source.javac.JavacSourceIndexer;

/**
 * Type hierarchy (prepare / supertypes / subtypes) for both compiler backends.
 */
class TypeHierarchyTest {

    @TempDir
    Path workspace;

    private InMemoryIndex index;
    private ClasspathOrder classpath;
    private Map<String, String> attachedSources;
    private String workspaceUri;
    private String useUri;

    @BeforeEach
    void setUp() throws Exception {
        index = new InMemoryIndex();
        Path jdk = Path.of(System.getProperty("java.home"));
        Path srcZip = jdk.resolve("lib/src.zip");
        org.junit.jupiter.api.Assumptions.assumeTrue(
                Files.isRegularFile(srcZip), "JDK src.zip not present");

        JrtInput jrt = new JrtInput(jdk);
        assertTrue(new Scanner().scanAll(List.of(jrt), index).isEmpty());

        workspaceUri = workspace.toUri().toString();
        if (!workspaceUri.endsWith("/")) {
            workspaceUri = workspaceUri + "/";
        }
        classpath = new ClasspathOrder(List.of(
                UriClasspathEntry.of(workspaceUri),
                UriClasspathEntry.of(jrt.sourceUri())), false);
        attachedSources = Map.of(jrt.sourceUri(), srcZip.toUri().toString());

        writeAndIndex("demo/Animal.java", """
                package demo;
                public class Animal {}
                """);
        writeAndIndex("demo/Mammal.java", """
                package demo;
                public class Mammal extends Animal {}
                """);
        writeAndIndex("demo/Dog.java", """
                package demo;
                public class Dog extends Mammal {}
                """);
        writeAndIndex("demo/Cat.java", """
                package demo;
                public class Cat extends Mammal {}
                """);
        writeAndIndex("demo/Pet.java", """
                package demo;
                public interface Pet {}
                """);
        writeAndIndex("demo/HouseDog.java", """
                package demo;
                public class HouseDog extends Dog implements Pet {}
                """);
        writeAndIndex("demo/Use.java", """
                package demo;
                class Use {
                    Mammal m;
                    Dog d;
                    Pet p;
                    HouseDog h;
                }
                """);
        useUri = workspace.resolve("demo/Use.java").toUri().toString();
    }

    @ParameterizedTest
    @ValueSource(strings = {"javac", "ecj"})
    void prepareAndWalkHierarchy(String backend) {
        AnalysisSession session = analyze(backend, useUri, read("demo/Use.java"));
        assertTrue(session.isUsable());

        TypeHierarchyItem mammal = session.prepareTypeHierarchy(positionOf("demo/Use.java", "Mammal")).orElseThrow();
        assertEquals("Mammal", mammal.getName());
        assertEquals("demo.Mammal", mammal.getDetail());

        List<TypeHierarchyItem> supers = session.typeHierarchySupertypes(mammal);
        assertEquals(Set.of("Animal"), names(supers));

        List<TypeHierarchyItem> animalSupers = session.typeHierarchySupertypes(supers.get(0));
        assertEquals(Set.of("Object"), names(animalSupers));

        List<TypeHierarchyItem> subtypes = session.typeHierarchySubtypes(mammal);
        assertEquals(Set.of("Dog", "Cat"), names(subtypes));

        TypeHierarchyItem dog = subtypes.stream()
                .filter(i -> "Dog".equals(i.getName()))
                .findFirst()
                .orElseThrow();
        assertEquals(Set.of("HouseDog"), names(session.typeHierarchySubtypes(dog)));

        TypeHierarchyItem pet = session.prepareTypeHierarchy(positionOf("demo/Use.java", "Pet")).orElseThrow();
        assertEquals(Set.of("HouseDog"), names(session.typeHierarchySubtypes(pet)));

        TypeHierarchyItem houseDog = session.prepareTypeHierarchy(positionOf("demo/Use.java", "HouseDog")).orElseThrow();
        assertEquals(Set.of("Dog", "Pet"), names(session.typeHierarchySupertypes(houseDog)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"javac", "ecj"})
    void prepareOnFieldReturnsEmpty(String backend) {
        AnalysisSession session = analyze(backend, useUri, read("demo/Use.java"));
        assertTrue(session.isUsable());
        // Line 2: "    Mammal m;" — character on field name `m`
        assertTrue(session.prepareTypeHierarchy(new Position(2, 11)).isEmpty());
    }

    /**
     * Reverse dependents (app module) must show as subtypes of a type defined
     * in lib even when the lib session classpath does not contain app.
     */
    @ParameterizedTest
    @ValueSource(strings = {"javac", "ecj"})
    void subtypesIncludeReverseDependents(String backend) throws Exception {
        Path jdk = Path.of(System.getProperty("java.home"));
        Path srcZip = jdk.resolve("lib/src.zip");
        org.junit.jupiter.api.Assumptions.assumeTrue(
                Files.isRegularFile(srcZip), "JDK src.zip not present");

        InMemoryIndex multiIndex = new InMemoryIndex();
        JrtInput jrt = new JrtInput(jdk);
        assertTrue(new Scanner().scanAll(List.of(jrt), multiIndex).isEmpty());

        String libUri = ensureTrailingSlash(workspace.resolve("lib").toUri().toString());
        String appUri = ensureTrailingSlash(workspace.resolve("app").toUri().toString());
        Map<String, String> attached = Map.of(jrt.sourceUri(), srcZip.toUri().toString());

        writeAndIndexAt(multiIndex, "lib", "api/Node.java", """
                package api;
                public interface Node {}
                """, libUri);
        writeAndIndexAt(multiIndex, "app", "app/TestingNode.java", """
                package app;
                import api.Node;
                public class TestingNode implements Node {}
                """, appUri);

        ClasspathOrder libCp = new ClasspathOrder(List.of(
                UriClasspathEntry.of(libUri),
                UriClasspathEntry.of(jrt.sourceUri())), false);
        ClasspathOrder appCp = new ClasspathOrder(List.of(
                UriClasspathEntry.of(appUri),
                UriClasspathEntry.of(libUri),
                UriClasspathEntry.of(jrt.sourceUri())), false);
        Function<String, ClasspathOrder> classPathFor = uri -> {
            if (uri != null && uri.startsWith(appUri)) return appCp;
            if (uri != null && uri.startsWith(libUri)) return libCp;
            return ClasspathOrder.UNRESTRICTED;
        };

        String nodeUri = workspace.resolve("lib/api/Node.java").toUri().toString();
        String nodeSource = Files.readString(workspace.resolve("lib/api/Node.java"), StandardCharsets.UTF_8);
        AnalysisSession session = analyze(backend, nodeUri, nodeSource, multiIndex, libCp, attached);
        assertTrue(session.isUsable());

        TypeHierarchyItem node = session.prepareTypeHierarchy(new Position(1, 17)).orElseThrow();
        assertEquals("Node", node.getName());

        // Parent classpath alone cannot see reverse dependents.
        assertEquals(Set.of(), names(session.typeHierarchySubtypes(node)));

        // Per-URI classpath lookup finds TestingNode in the downstream module.
        assertEquals(Set.of("TestingNode"), names(session.typeHierarchySubtypes(node, classPathFor)));
    }

    @Test
    void subtypesExcludeShadowedSameNamedSuper() throws Exception {
        Path jdk = Path.of(System.getProperty("java.home"));
        Path srcZip = jdk.resolve("lib/src.zip");
        org.junit.jupiter.api.Assumptions.assumeTrue(
                Files.isRegularFile(srcZip), "JDK src.zip not present");

        InMemoryIndex multiIndex = new InMemoryIndex();
        JrtInput jrt = new JrtInput(jdk);
        assertTrue(new Scanner().scanAll(List.of(jrt), multiIndex).isEmpty());

        String libUri = ensureTrailingSlash(workspace.resolve("lib").toUri().toString());
        String otherUri = ensureTrailingSlash(workspace.resolve("other").toUri().toString());
        String appUri = ensureTrailingSlash(workspace.resolve("app").toUri().toString());
        Map<String, String> attached = Map.of(jrt.sourceUri(), srcZip.toUri().toString());

        writeAndIndexAt(multiIndex, "lib", "api/Node.java", """
                package api;
                public interface Node {}
                """, libUri);
        // Same FQN, different module — what the app depends on.
        writeAndIndexAt(multiIndex, "other", "api/Node.java", """
                package api;
                public interface Node {}
                """, otherUri);
        writeAndIndexAt(multiIndex, "app", "app/TestingNode.java", """
                package app;
                import api.Node;
                public class TestingNode implements Node {}
                """, appUri);

        ClasspathOrder libCp = new ClasspathOrder(List.of(
                UriClasspathEntry.of(libUri),
                UriClasspathEntry.of(jrt.sourceUri())), false);
        ClasspathOrder appCp = new ClasspathOrder(List.of(
                UriClasspathEntry.of(appUri),
                UriClasspathEntry.of(otherUri),
                UriClasspathEntry.of(jrt.sourceUri())), false);
        Function<String, ClasspathOrder> classPathFor = uri -> {
            if (uri != null && uri.startsWith(appUri)) return appCp;
            if (uri != null && uri.startsWith(libUri)) return libCp;
            if (uri != null && uri.startsWith(otherUri)) {
                return new ClasspathOrder(List.of(
                        UriClasspathEntry.of(otherUri),
                        UriClasspathEntry.of(jrt.sourceUri())), false);
            }
            return ClasspathOrder.UNRESTRICTED;
        };

        String nodeUri = workspace.resolve("lib/api/Node.java").toUri().toString();
        String nodeSource = Files.readString(workspace.resolve("lib/api/Node.java"), StandardCharsets.UTF_8);
        AnalysisSession session = analyze("javac", nodeUri, nodeSource, multiIndex, libCp, attached);
        assertTrue(session.isUsable());

        TypeHierarchyItem node = session.prepareTypeHierarchy(new Position(1, 17)).orElseThrow();
        // App sees other/api.Node, not lib/api.Node — must not appear under lib's Node.
        assertEquals(Set.of(), names(session.typeHierarchySubtypes(node, classPathFor)));
    }

    private void writeAndIndex(String relativePath, String source) throws Exception {
        Path file = workspace.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source, StandardCharsets.UTF_8);
        JavacSourceIndexer.index(relativePath, workspaceUri, source, index);
    }

    private void writeAndIndexAt(
            InMemoryIndex targetIndex,
            String rootDir,
            String relativePath,
            String source,
            String sourceUri) throws Exception {
        Path file = workspace.resolve(rootDir).resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source, StandardCharsets.UTF_8);
        JavacSourceIndexer.index(relativePath, sourceUri, source, targetIndex);
    }

    private String read(String relativePath) {
        try {
            return Files.readString(workspace.resolve(relativePath), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private Position positionOf(String relativePath, String needle) {
        String source = read(relativePath);
        int offset = source.indexOf(needle);
        assertTrue(offset >= 0, "needle not found: " + needle);
        int line = 0;
        int lastBreak = -1;
        for (int i = 0; i < offset; i++) {
            if (source.charAt(i) == '\n') {
                line++;
                lastBreak = i;
            }
        }
        return new Position(line, offset - lastBreak - 1);
    }

    private AnalysisSession analyze(String backend, String uri, String source) {
        return analyze(backend, uri, source, index, classpath, attachedSources);
    }

    private AnalysisSession analyze(
            String backend,
            String uri,
            String source,
            InMemoryIndex analyzeIndex,
            ClasspathOrder analyzeClasspath,
            Map<String, String> attached) {
        WorkspaceCompiler compiler = "ecj".equals(backend)
                ? new EcjWorkspaceCompiler(new AstDeclarationLocator(EcjDietSources::lower), attached)
                : new JavacWorkspaceCompiler(new AstDeclarationLocator(JavacDietSources::lower), attached);
        return compiler.analyze(uri, source, analyzeIndex, analyzeClasspath);
    }

    private static String ensureTrailingSlash(String uri) {
        return uri.endsWith("/") ? uri : uri + "/";
    }

    private static Set<String> names(List<TypeHierarchyItem> items) {
        return items.stream().map(TypeHierarchyItem::getName).collect(Collectors.toSet());
    }
}
