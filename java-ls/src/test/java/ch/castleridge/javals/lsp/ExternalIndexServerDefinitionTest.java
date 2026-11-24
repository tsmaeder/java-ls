/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;

import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import ch.castleridge.javals.indexing.shard.IndexTcpServer;

/**
 * End-to-end: LS talks to an external TCP index server for a Maven-layout
 * dependency jar; go-to-definition still lands in the attached sources jar,
 * and local workspace types still resolve locally.
 */
class ExternalIndexServerDefinitionTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(120);

    private static final String GREETER_SOURCE = """
            package com.example;

            public class Greeter {
                public String greet(String name) {
                    return "hello " + name;
                }
            }
            """;

    @Test
    void goToDefinitionWorksWithExternalMavenIndexServer(@TempDir Path workspace) throws Exception {
        Dependency dependency = buildMavenLayoutDependency(workspace);

        Path sourceDir = workspace.resolve("src/main/java/demo");
        Files.createDirectories(sourceDir);

        Path helperFile = sourceDir.resolve("Helper.java");
        Files.writeString(helperFile, """
                package demo;

                public class Helper {
                }
                """, StandardCharsets.UTF_8);

        Path mainFile = sourceDir.resolve("Main.java");
        Files.writeString(mainFile, """
                package demo;

                import com.example.Greeter;

                public class Main {
                    void run(Greeter greeter, Helper helper) {
                    }
                }
                """, StandardCharsets.UTF_8);

        writeMbtJson(workspace, dependency);

        try (IndexTcpServer server = new IndexTcpServer(0)) {
            server.start();

            Map<String, Object> initOptions = Map.of(
                    "delegationPolicy", "maven-jdk",
                    "indexServers", List.of(Map.of(
                            "id", "maven",
                            "endpoint", "127.0.0.1:" + server.port(),
                            "roles", List.of("maven"))));

            try (LspDiagnosticsHarness harness =
                    LspDiagnosticsHarness.start(workspace, TIMEOUT, initOptions)) {
                harness.awaitIndexReady(TIMEOUT);

                List<String> logs = harness.logMessages();
                assertTrue(
                        logs.stream().anyMatch(m -> m != null && m.contains("Connected index server id=maven")),
                        () -> "expected Connected index server log, got: " + logs);
                assertTrue(
                        logs.stream().anyMatch(m -> m != null && m.contains("Delegated")),
                        () -> "expected Delegated sources log, got: " + logs);

                List<org.eclipse.lsp4j.Diagnostic> diagnostics =
                        harness.openAndAwaitDiagnostics(mainFile, TIMEOUT);
                assertFalse(
                        diagnostics.stream().anyMatch(d -> d.getSeverity() != null
                                && d.getSeverity().getValue() <= 1
                                && d.getMessage() != null
                                && d.getMessage().contains("Greeter")),
                        () -> "unexpected Greeter errors: " + diagnostics);

                List<String> lines = Files.readAllLines(mainFile);
                int runLine = -1;
                for (int i = 0; i < lines.size(); i++) {
                    if (lines.get(i).contains("void run(")) {
                        runLine = i;
                        break;
                    }
                }
                assertTrue(runLine >= 0, "expected void run(...) in Main.java");
                String run = lines.get(runLine);

                List<Location> greeterDefs = harness.definitionAt(
                        mainFile.toUri(), new Position(runLine, run.indexOf("Greeter")));
                assertEquals(1, greeterDefs.size(), () -> "expected one Greeter definition, got: " + greeterDefs);
                assertEquals(
                        "jar:" + dependency.sourcesJar().toUri() + "!/com/example/Greeter.java",
                        greeterDefs.get(0).getUri());
                assertEquals(new Position(2, "public class ".length()),
                        greeterDefs.get(0).getRange().getStart());

                List<Location> helperDefs = harness.definitionAt(
                        mainFile.toUri(), new Position(runLine, run.indexOf("Helper")));
                assertEquals(1, helperDefs.size(), () -> "expected one Helper definition, got: " + helperDefs);
                assertEquals(helperFile.toUri().toString(), helperDefs.get(0).getUri());
            }
        }
    }

    private static void writeMbtJson(Path workspace, Dependency dependency) throws Exception {
        String binUri = dependency.binaryJar().toUri().toString();
        String srcUri = dependency.sourcesJar().toUri().toString();
        Files.writeString(workspace.resolve("mbt.json"), """
                {
                  "namespaces": {
                    "org.example:demo:1.0:main": {
                      "javacOptions": ["-source", "21"],
                      "sources": ["src/main/java"],
                      "dependencyModules": ["greeter"],
                      "dependsOn": []
                    }
                  },
                  "dependencyModules": [
                    {
                      "id": "greeter",
                      "jar": "%s",
                      "sources": "%s"
                    }
                  ]
                }
                """.formatted(binUri, srcUri), StandardCharsets.UTF_8);
    }

    private static Dependency buildMavenLayoutDependency(Path workspace) throws Exception {
        Path sourceDir = Files.createDirectories(workspace.resolve("dep/src/com/example"));
        Path sourceFile = sourceDir.resolve("Greeter.java");
        Files.writeString(sourceFile, GREETER_SOURCE, StandardCharsets.UTF_8);

        Path classes = Files.createDirectories(workspace.resolve("dep/classes"));
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        StandardJavaFileManager files = compiler.getStandardFileManager(
                null, Locale.ROOT, StandardCharsets.UTF_8);
        files.setLocation(StandardLocation.CLASS_OUTPUT, List.of(classes.toFile()));
        boolean compiled = compiler.getTask(null, files, d -> {}, List.of(), List.of(),
                files.getJavaFileObjects(sourceFile)).call();
        assertTrue(compiled, "the dependency must compile");
        files.close();

        Path mavenDir = Files.createDirectories(
                workspace.resolve(".m2/repository/com/example/greeter/1.0"));
        Path binaryJar = mavenDir.resolve("greeter-1.0.jar");
        Path sourcesJar = mavenDir.resolve("greeter-1.0-sources.jar");
        zip(binaryJar, Map.of(
                "com/example/Greeter.class",
                Files.readAllBytes(classes.resolve("com/example/Greeter.class"))));
        zip(sourcesJar, Map.of(
                "com/example/Greeter.java",
                GREETER_SOURCE.getBytes(StandardCharsets.UTF_8)));
        return new Dependency(binaryJar, sourcesJar);
    }

    private static void zip(Path archive, Map<String, byte[]> entries) throws Exception {
        try (OutputStream out = Files.newOutputStream(archive);
                ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
    }

    private record Dependency(Path binaryJar, Path sourcesJar) {}
}
