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
package ch.castleridge.javals.indexing.cli;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import ch.castleridge.javals.indexing.identifier.IdentifierIndexKind;
import ch.castleridge.javals.indexing.index.InMemoryIndex;
import ch.castleridge.javals.indexing.mbt.MbtInfo;
import ch.castleridge.javals.indexing.mbt.MbtJson;
import ch.castleridge.javals.indexing.scan.DirInput;
import ch.castleridge.javals.indexing.scan.InputSource;
import ch.castleridge.javals.indexing.scan.JarInput;
import ch.castleridge.javals.indexing.scan.JrtInput;
import ch.castleridge.javals.indexing.model.StringTable;
import ch.castleridge.javals.indexing.scan.ScanResult;
import ch.castleridge.javals.indexing.scan.Scanner;
import ch.castleridge.javals.indexing.source.SourceIndexer;

/**
 * Minimal CLI driver around {@link Scanner}. Accepted tokens:
 *
 * <pre>
 *   --dir &lt;path&gt;                    index a directory recursively
 *   --jar &lt;path&gt;                    index a jar file
 *   --jrt [module]                 index jrt:/ (every module if no name is given)
 *   --mbt &lt;path&gt;                    read an mbt.json file and index every source/class/jar/jdk it references
 *   --identifier-index bloom|inverted
 *   --source-indexer javac|ecj|turbine
 *   --json-out &lt;path&gt;               write machine-readable stats JSON
 *   --code-root &lt;path&gt;              workspace root used for sourceBytes / javaFileCount
 * </pre>
 */
public final class IndexDecompilerMain {

    private record CliOptions(
            List<InputSource> sources,
            IdentifierIndexKind identifierKind,
            String sourceIndexerName,
            SourceIndexer sourceIndexer,
            Path jsonOut,
            Path codeRoot,
            Path mbtPath) {}

    public static void main(String[] args) {
        CliOptions options = parseArgs(args);
        if (options.sources().isEmpty()) {
            System.err.println("Usage: --dir <path> | --jar <path> | --jrt [module] | --mbt <mbt.json>"
                    + " [--identifier-index bloom|inverted] [--source-indexer javac|ecj|turbine]"
                    + " [--json-out <path>] [--code-root <path>]");
            System.exit(2);
        }

        resetPeakHeap();
        long baselineBytes = sampleUsedHeapBytes();

        InMemoryIndex index = new InMemoryIndex(options.identifierKind());
        Scanner scanner = new Scanner(options.sourceIndexer());
        ScanResult scan = scanner.scan(options.sources(), index);
        List<Throwable> failures = scan.failures();

        long retainedBytes = sampleUsedHeapBytes();
        long peakBytes = peakUsedHeapBytes();
        long indexBytes = Math.max(0L, retainedBytes - baselineBytes);
        int types = index.size();
        int entries = index.entryCount();

        System.out.println("Source indexer: " + options.sourceIndexerName());
        System.out.println("Identifier index: " + options.identifierKind());
        System.out.println("Indexed types: " + types);
        System.out.println("Indexed entries: " + entries);
        System.out.println("Identifier resources: " + index.identifierIndex().resourceCount());
        System.out.println("Elapsed: " + scan.elapsedMs() + " ms"
                + " (jdk: " + scan.jdkMs() + " ms, source files: "
                + scan.sourceFilesMs() + " ms, jars: " + scan.jarFilesMs() + " ms)");
        System.out.println(StringTable.formatStats());
        if (!scan.indexWorkMsByExtension().isEmpty()) {
            System.out.println("Index work by extension (summed parallel task ms): "
                    + formatWorkMs(scan.indexWorkMsByExtension()));
        }
        System.out.println("Memory (heap, JVM delta):");
        System.out.println("  baseline:  " + formatBytes(baselineBytes));
        System.out.println("  retained:  " + formatBytes(retainedBytes)
                + " (index delta: " + formatBytes(indexBytes) + ")");
        System.out.println("  peak:      " + formatBytes(peakBytes));
        if (types > 0) {
            System.out.println("  per type:  " + formatBytes(indexBytes / (long) types));
        }
        if (entries > 0) {
            System.out.println("  per entry: " + formatBytes(indexBytes / (long) entries));
        }

        HeapSizeEstimator est = new HeapSizeEstimator();
        long estimatedBytes = est.estimate(index);
        HeapSizeEstimator idEst = new HeapSizeEstimator();
        long estimatedIdentifierBytes = idEst.estimate(index.identifierIndex());
        System.out.println("Memory (shape-based estimate):");
        System.out.println("  total:     " + formatBytes(estimatedBytes));
        System.out.println("  identifier:" + formatBytes(estimatedIdentifierBytes));
        if (types > 0) {
            System.out.println("  per type:  " + formatBytes(estimatedBytes / (long) types));
        }
        if (entries > 0) {
            System.out.println("  per entry: " + formatBytes(estimatedBytes / (long) entries));
        }
        System.out.println("  top contributors:");
        for (String row : est.topByBytes(15)) {
            System.out.println("    " + row);
        }

        Path codeRoot = options.codeRoot();
        if (codeRoot == null && options.mbtPath() != null) {
            codeRoot = workspaceForMbt(options.mbtPath());
        }
        SourceCodeStats codeStats = codeRoot == null
                ? new SourceCodeStats(0, 0L)
                : measureSourceCode(codeRoot);

        if (options.jsonOut() != null) {
            try {
                writeJson(options.jsonOut(), options, codeRoot, codeStats, types, entries,
                        index.identifierIndex().resourceCount(), scan.elapsedMs(),
                        indexBytes, peakBytes, estimatedBytes, estimatedIdentifierBytes,
                        failures.size());
                System.out.println("Wrote JSON stats: " + options.jsonOut());
            } catch (IOException e) {
                fail("Failed writing " + options.jsonOut() + ": " + e.getMessage());
            }
        }

        if (!failures.isEmpty()) {
            System.out.println("Failures: " + failures.size());
            for (Throwable t : failures) {
                System.out.println("  " + t.getClass().getSimpleName() + ": " + t.getMessage());
            }
        }
    }

    private record SourceCodeStats(int javaFileCount, long sourceBytes) {}

    private static SourceCodeStats measureSourceCode(Path root) {
        if (root == null || !Files.isDirectory(root)) {
            return new SourceCodeStats(0, 0L);
        }
        Set<String> skip = Set.of("build", "target", ".git", ".gradle", "node_modules", ".idea");
        int[] count = {0};
        long[] bytes = {0L};
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
                    if (skip.contains(name)) return FileVisitResult.SKIP_SUBTREE;
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    String name = file.getFileName().toString();
                    if (name.endsWith(".java")) {
                        count[0]++;
                        bytes[0] += attrs.size();
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
            return new SourceCodeStats(0, 0L);
        }
        return new SourceCodeStats(count[0], bytes[0]);
    }

    private static void writeJson(
            Path out,
            CliOptions options,
            Path codeRoot,
            SourceCodeStats codeStats,
            int types,
            int entries,
            int identifierResources,
            long elapsedMs,
            long heapDeltaBytes,
            long peakBytes,
            long estimatedTotalBytes,
            long estimatedIdentifierBytes,
            int failureCount) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append('{');
        appendJson(sb, "sourceIndexer", options.sourceIndexerName(), true);
        appendJson(sb, "identifierKind", options.identifierKind().name().toLowerCase(Locale.ROOT), false);
        appendJson(sb, "codeRoot", codeRoot == null ? null : codeRoot.toString(), false);
        appendJson(sb, "mbtPath", options.mbtPath() == null ? null : options.mbtPath().toString(), false);
        appendJson(sb, "javaFileCount", codeStats.javaFileCount(), false);
        appendJson(sb, "sourceBytes", codeStats.sourceBytes(), false);
        appendJson(sb, "types", types, false);
        appendJson(sb, "entries", entries, false);
        appendJson(sb, "identifierResources", identifierResources, false);
        appendJson(sb, "elapsedMs", elapsedMs, false);
        appendJson(sb, "heapDeltaBytes", heapDeltaBytes, false);
        appendJson(sb, "peakBytes", peakBytes, false);
        appendJson(sb, "estimatedTotalBytes", estimatedTotalBytes, false);
        appendJson(sb, "estimatedIdentifierBytes", estimatedIdentifierBytes, false);
        appendJson(sb, "failures", failureCount, false);
        sb.append('}');
        if (out.getParent() != null) {
            Files.createDirectories(out.getParent());
        }
        Files.writeString(out, sb.toString(), StandardCharsets.UTF_8);
    }

    private static void appendJson(StringBuilder sb, String key, Object value, boolean first) {
        if (!first) sb.append(',');
        sb.append('"').append(key).append('"').append(':');
        if (value == null) {
            sb.append("null");
        } else if (value instanceof Number || value instanceof Boolean) {
            sb.append(value);
        } else {
            sb.append('"').append(escapeJson(value.toString())).append('"');
        }
    }

    private static String escapeJson(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static long sampleUsedHeapBytes() {
        for (int i = 0; i < 3; i++) {
            System.gc();
            try {
                Thread.sleep(20L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
    }

    private static long peakUsedHeapBytes() {
        long peak = 0L;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() != MemoryType.HEAP) continue;
            MemoryUsage usage = pool.getPeakUsage();
            if (usage != null) peak += usage.getUsed();
        }
        return peak;
    }

    private static void resetPeakHeap() {
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() != MemoryType.HEAP) continue;
            try {
                pool.resetPeakUsage();
            } catch (UnsupportedOperationException ignored) {
            }
        }
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return String.format("%.1f KiB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024.0) return String.format("%.1f MiB", mb);
        return String.format("%.2f GiB", mb / 1024.0);
    }

    private static String formatWorkMs(Map<String, Long> workMs) {
        StringBuilder sb = new StringBuilder();
        for (String ext : new TreeSet<>(workMs.keySet())) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(ext).append(": ").append(workMs.get(ext)).append(" ms");
        }
        return sb.toString();
    }

    private static CliOptions parseArgs(String[] args) {
        List<InputSource> sources = new ArrayList<>();
        IdentifierIndexKind kind = IdentifierIndexKind.BLOOM;
        String sourceIndexerName = "javac";
        Path jsonOut = null;
        Path codeRoot = null;
        Path mbtPath = null;
        int i = 0;
        while (i < args.length) {
            String a = args[i];
            switch (a) {
                case "--dir" -> {
                    if (i + 1 >= args.length) fail("--dir requires a path");
                    sources.add(new DirInput(Path.of(args[++i])));
                }
                case "--jar" -> {
                    if (i + 1 >= args.length) fail("--jar requires a path");
                    sources.add(new JarInput(Path.of(args[++i])));
                }
                case "--jrt" -> {
                    sources.add(new JrtInput(Path.of(System.getProperty("java.home"))));
                }
                case "--mbt" -> {
                    if (i + 1 >= args.length) fail("--mbt requires a path");
                    mbtPath = Path.of(args[++i]).toAbsolutePath().normalize();
                    try {
                        MbtInfo info = MbtJson.read(mbtPath);
                        sources.addAll(MbtJson.toInputSources(info, workspaceForMbt(mbtPath)));
                    } catch (IOException e) {
                        fail("Failed reading " + mbtPath + ": " + e.getMessage());
                    }
                }
                case "--identifier-index" -> {
                    if (i + 1 >= args.length) fail("--identifier-index requires bloom|inverted");
                    try {
                        kind = IdentifierIndexKind.parse(args[++i]);
                    } catch (IllegalArgumentException e) {
                        fail("--identifier-index must be bloom or inverted");
                    }
                }
                case "--source-indexer" -> {
                    if (i + 1 >= args.length) fail("--source-indexer requires javac|ecj|turbine");
                    sourceIndexerName = args[++i].trim().toLowerCase(Locale.ROOT);
                    if (!Set.of("javac", "ecj", "turbine").contains(sourceIndexerName)) {
                        fail("--source-indexer must be javac, ecj, or turbine");
                    }
                }
                case "--json-out" -> {
                    if (i + 1 >= args.length) fail("--json-out requires a path");
                    jsonOut = Path.of(args[++i]);
                }
                case "--code-root" -> {
                    if (i + 1 >= args.length) fail("--code-root requires a path");
                    codeRoot = Path.of(args[++i]);
                }
                default -> fail("Unknown argument: " + a);
            }
            i++;
        }
        return new CliOptions(
                sources,
                kind,
                sourceIndexerName,
                SourceIndexer.of(sourceIndexerName),
                jsonOut,
                codeRoot,
                mbtPath);
    }

    /**
     * {@code mbt.json} under {@code .javals/} or {@code .metals/} is relative to
     * the project root (parent of that directory); otherwise the file's parent.
     */
    private static Path workspaceForMbt(Path mbtPath) {
        Path absolute = mbtPath.toAbsolutePath().normalize();
        Path parent = absolute.getParent();
        if (parent != null && parent.getFileName() != null) {
            String name = parent.getFileName().toString();
            if (".javals".equals(name) || ".metals".equals(name)) {
                Path root = parent.getParent();
                if (root != null) return root;
            }
        }
        return parent;
    }

    private static void fail(String msg) {
        System.err.println(msg);
        System.exit(2);
    }
}
