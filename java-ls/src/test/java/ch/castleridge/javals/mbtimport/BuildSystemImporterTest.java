/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.mbtimport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BuildSystemImporterTest {

    @TempDir
    Path temp;

    @Test
    void runsJarPreferenceWithJavaJar() throws Exception {
        Path workspace = temp.resolve("ws");
        Files.createDirectories(workspace);
        Path fakeJar = temp.resolve("maven-extractor.jar");
        Files.writeString(fakeJar, "fake");

        AtomicInteger runs = new AtomicInteger();
        AtomicReference<List<String>> seen = new AtomicReference<>();
        BuildSystemImporter importer = new BuildSystemImporter(
                Map.of(BuildSystems.MAVEN, fakeJar.toString()),
                (command, log) -> {
                    runs.incrementAndGet();
                    seen.set(List.copyOf(command));
                    assertTrue(command.contains("-jar"));
                    assertTrue(command.contains(fakeJar.toString()));
                    Path output = Path.of(command.get(command.indexOf("--output") + 1));
                    Files.createDirectories(output.getParent());
                    Files.writeString(output, """
                            {
                              "namespaces": { "x:y:1": { "sources": ["/s"], "javacOptions": ["-g"] } },
                              "dependencyModules": []
                            }
                            """);
                    return 0;
                });

        importer.importAndMerge(workspace, (t, m) -> {});

        assertEquals(1, runs.get());
        assertTrue(Files.isRegularFile(BuildSystems.mergedPath(workspace)));
        assertTrue(Files.readString(BuildSystems.mergedPath(workspace)).contains("javacOptions"));
        assertTrue(ImporterCommand.isJar(fakeJar.toString()));
        assertEquals(ImporterCommand.javaExecutable(), seen.get().get(0));
    }

    @Test
    void runsNonJarPreferenceViaShell() throws Exception {
        Path workspace = temp.resolve("ws");
        Files.createDirectories(workspace);
        String script = temp.resolve("import.sh").toString();

        AtomicReference<List<String>> seen = new AtomicReference<>();
        BuildSystemImporter importer = new BuildSystemImporter(
                Map.of(BuildSystems.MAVEN, script),
                (command, log) -> {
                    seen.set(List.copyOf(command));
                    Path output = BuildSystems.fragmentPath(workspace, BuildSystems.MAVEN);
                    Files.createDirectories(output.getParent());
                    Files.writeString(output, """
                            {"namespaces":{},"dependencyModules":[]}
                            """);
                    return 0;
                });

        importer.importAndMerge(workspace, (t, m) -> {});

        List<String> command = seen.get();
        assertFalse(command.contains("-jar"));
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        if (windows) {
            assertEquals("cmd.exe", command.get(0));
            assertTrue(command.get(command.size() - 1).contains(script));
        } else {
            assertEquals("/bin/sh", command.get(0));
            assertEquals("-c", command.get(1));
            assertTrue(command.get(2).startsWith(script));
        }
    }

    @Test
    void resolveScriptsOverlaysPreferencesOnDefaults() {
        Map<String, String> resolved = BuildSystemImporter.resolveScripts(
                Map.of(BuildSystems.MAVEN, "/custom/importer.jar"));
        assertEquals("/custom/importer.jar", resolved.get(BuildSystems.MAVEN));
    }

    @Test
    void resolveScriptsKeepsMavenImporterJarDefault() {
        Map<String, String> resolved = BuildSystemImporter.resolveScripts(Map.of());
        assertEquals(BuildSystemImporter.DEFAULT_MAVEN_IMPORTER, resolved.get(BuildSystems.MAVEN));
    }

    @Test
    void resolveScriptsKeepsGradleExtractorJarDefault() {
        Map<String, String> resolved = BuildSystemImporter.resolveScripts(Map.of());
        assertEquals(BuildSystemImporter.DEFAULT_GRADLE_IMPORTER, resolved.get(BuildSystems.GRADLE));
    }

    @Test
    void resolveScriptsRegistersUnknownBuildSystems() {
        Map<String, String> resolved = BuildSystemImporter.resolveScripts(
                Map.of("custom", "/tools/custom-importer.jar"));
        assertEquals(BuildSystemImporter.DEFAULT_MAVEN_IMPORTER, resolved.get(BuildSystems.MAVEN));
        assertEquals(BuildSystemImporter.DEFAULT_GRADLE_IMPORTER, resolved.get(BuildSystems.GRADLE));
        assertEquals("/tools/custom-importer.jar", resolved.get("custom"));
    }

    @Test
    void runsMultipleImportersInParallel() throws Exception {
        Path workspace = temp.resolve("ws");
        Files.createDirectories(workspace);
        Path mavenJar = temp.resolve("maven-extractor.jar");
        Path gradleJar = temp.resolve("gradle-extractor.jar");
        Files.writeString(mavenJar, "fake");
        Files.writeString(gradleJar, "fake");

        CountDownLatch bothEntered = new CountDownLatch(2);
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger peakInFlight = new AtomicInteger();
        AtomicInteger runs = new AtomicInteger();

        Map<String, String> scripts = new LinkedHashMap<>();
        scripts.put(BuildSystems.MAVEN, mavenJar.toString());
        scripts.put(BuildSystems.GRADLE, gradleJar.toString());

        BuildSystemImporter importer = new BuildSystemImporter(scripts, (command, log) -> {
            runs.incrementAndGet();
            int current = inFlight.incrementAndGet();
            peakInFlight.accumulateAndGet(current, Math::max);
            bothEntered.countDown();
            assertTrue(bothEntered.await(5, TimeUnit.SECONDS), "importers did not overlap");
            Path output = Path.of(command.get(command.indexOf("--output") + 1));
            Files.createDirectories(output.getParent());
            String system = output.getFileName().toString().startsWith("mbt.json.maven") ? "maven" : "gradle";
            Files.writeString(
                    output,
                    """
                    {
                      "namespaces": { "%s:ns": { "sources": ["/s"] } },
                      "dependencyModules": []
                    }
                    """
                            .formatted(system));
            inFlight.decrementAndGet();
            return 0;
        });

        importer.importAndMerge(workspace, (t, m) -> {});

        assertEquals(2, runs.get());
        assertTrue(peakInFlight.get() >= 2, "expected overlapping importer runs, peak=" + peakInFlight.get());
        assertTrue(Files.isRegularFile(BuildSystems.fragmentPath(workspace, BuildSystems.MAVEN)));
        assertTrue(Files.isRegularFile(BuildSystems.fragmentPath(workspace, BuildSystems.GRADLE)));
        assertTrue(Files.isRegularFile(BuildSystems.mergedPath(workspace)));
        String merged = Files.readString(BuildSystems.mergedPath(workspace));
        assertTrue(merged.contains("maven:ns"));
        assertTrue(merged.contains("gradle:ns"));
    }

    @Test
    void runsUnknownBuildSystemImporterAndMergesFragment() throws Exception {
        Path workspace = temp.resolve("ws");
        Files.createDirectories(workspace);
        Path customJar = temp.resolve("custom.jar");
        Files.writeString(customJar, "fake");

        AtomicInteger runs = new AtomicInteger();
        BuildSystemImporter importer = new BuildSystemImporter(
                Map.of("custom", customJar.toString()),
                (command, log) -> {
                    runs.incrementAndGet();
                    assertTrue(command.contains(customJar.toString()));
                    Path output = Path.of(command.get(command.indexOf("--output") + 1));
                    assertEquals(
                            BuildSystems.fragmentPath(workspace, "custom").toAbsolutePath().normalize(),
                            output.toAbsolutePath().normalize());
                    Files.createDirectories(output.getParent());
                    Files.writeString(output, """
                            {
                              "namespaces": { "custom:ns": { "sources": ["/c"] } },
                              "dependencyModules": []
                            }
                            """);
                    return 0;
                });

        importer.importAndMerge(workspace, (t, m) -> {});

        assertEquals(1, runs.get());
        assertTrue(Files.isRegularFile(BuildSystems.fragmentPath(workspace, "custom")));
        assertTrue(Files.isRegularFile(BuildSystems.mergedPath(workspace)));
        assertTrue(Files.readString(BuildSystems.mergedPath(workspace)).contains("custom:ns"));
    }

    @Test
    void writesGeneratedSourceRulesAndPassesFlag() throws Exception {
        Path workspace = temp.resolve("ws");
        Files.createDirectories(workspace);
        Path fakeJar = temp.resolve("maven-extractor.jar");
        Files.writeString(fakeJar, "fake");

        AtomicReference<List<String>> seen = new AtomicReference<>();
        String rulesJson = "[{\"pluginKey\":\"org.example:x\",\"enabled\":false}]";
        BuildSystemImporter importer = new BuildSystemImporter(
                Map.of(BuildSystems.MAVEN, fakeJar.toString()),
                rulesJson,
                (command, log) -> {
                    seen.set(List.copyOf(command));
                    Path output = Path.of(command.get(command.indexOf("--output") + 1));
                    Files.createDirectories(output.getParent());
                    Files.writeString(output, """
                            {"namespaces":{},"dependencyModules":[]}
                            """);
                    return 0;
                });

        importer.importAndMerge(workspace, (t, m) -> {});

        Path rulesFile = workspace.resolve(".javals").resolve(BuildSystemImporter.GENERATED_SOURCE_RULES_FILE);
        assertTrue(Files.isRegularFile(rulesFile));
        assertEquals(rulesJson, Files.readString(rulesFile));
        List<String> command = seen.get();
        assertTrue(command.contains("--generated-source-rules"));
        assertEquals(
                rulesFile.toAbsolutePath().normalize().toString(),
                command.get(command.indexOf("--generated-source-rules") + 1));
    }

    @Test
    void preservesGeneratedSourceRulesMtimeWhenContentUnchanged() throws Exception {
        Path workspace = temp.resolve("ws");
        Files.createDirectories(workspace);
        Path fakeJar = temp.resolve("maven-extractor.jar");
        Files.writeString(fakeJar, "fake");

        String rulesJson = "[{\"pluginKey\":\"org.example:x\",\"enabled\":false}]";
        BuildSystemImporter.ProcessRunner runner = (command, log) -> {
            Path output = Path.of(command.get(command.indexOf("--output") + 1));
            Files.createDirectories(output.getParent());
            Files.writeString(output, """
                    {"namespaces":{},"dependencyModules":[]}
                    """);
            return 0;
        };
        BuildSystemImporter importer =
                new BuildSystemImporter(Map.of(BuildSystems.MAVEN, fakeJar.toString()), rulesJson, runner);

        importer.importAndMerge(workspace, (t, m) -> {});

        Path rulesFile = workspace.resolve(".javals").resolve(BuildSystemImporter.GENERATED_SOURCE_RULES_FILE);
        FileTime mtimeAfterFirst = Files.getLastModifiedTime(rulesFile);
        Thread.sleep(15);

        importer.importAndMerge(workspace, (t, m) -> {});

        assertEquals(mtimeAfterFirst, Files.getLastModifiedTime(rulesFile));
        assertEquals(rulesJson, Files.readString(rulesFile));
    }

    @Test
    void rewritesGeneratedSourceRulesWhenContentChanges() throws Exception {
        Path workspace = temp.resolve("ws");
        Files.createDirectories(workspace);
        Path fakeJar = temp.resolve("maven-extractor.jar");
        Files.writeString(fakeJar, "fake");

        BuildSystemImporter.ProcessRunner runner = (command, log) -> {
            Path output = Path.of(command.get(command.indexOf("--output") + 1));
            Files.createDirectories(output.getParent());
            Files.writeString(output, """
                    {"namespaces":{},"dependencyModules":[]}
                    """);
            return 0;
        };

        String firstRules = "[{\"pluginKey\":\"org.example:x\",\"enabled\":false}]";
        new BuildSystemImporter(Map.of(BuildSystems.MAVEN, fakeJar.toString()), firstRules, runner)
                .importAndMerge(workspace, (t, m) -> {});

        Path rulesFile = workspace.resolve(".javals").resolve(BuildSystemImporter.GENERATED_SOURCE_RULES_FILE);
        FileTime mtimeAfterFirst = Files.getLastModifiedTime(rulesFile);
        Thread.sleep(15);

        String secondRules = "[{\"pluginKey\":\"org.example:y\",\"enabled\":false}]";
        new BuildSystemImporter(Map.of(BuildSystems.MAVEN, fakeJar.toString()), secondRules, runner)
                .importAndMerge(workspace, (t, m) -> {});

        assertEquals(secondRules, Files.readString(rulesFile));
        assertTrue(Files.getLastModifiedTime(rulesFile).compareTo(mtimeAfterFirst) > 0);
    }
}
