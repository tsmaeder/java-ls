# java-ls

java-ls is a proof-of-concept language server that is based on the idea of keeping an index of type declarations in source- and
classfiles in workspace and using that index to feed type analysis in the compiler. Computing this index is completely
dependency-free, meaning we can look at every source or class file in parallel and updating the index for a source file only affects the single
index entry for that file. This index can be made quite reasonable in size (400mb total heap for the Trino source workspace)
and grows linearly with workspace size (sources and jars). The index could also be precomputed and read from a file.

When we implement language server features like "go-to-definition" or "type hierarchy", we need to fully resolve the types in
the concerned source files. We do this analysis at runtime, but modify the compiler to directly build the resolved type objects
from the index instead of reading them from source or class files. It turns out this is really fast. The type analysis uses
the correct compile classpath for each file when resolving types, so references will be precise even with classpath shadowing.

java-ls can support different indexer and LSP feature set implementations. We currently support both javac as well as the Eclipse
compiler. The Eclipse compiler is generally around 50% faster at both indexing and analysis.

We also keep a Bloom filter index for each indexed file. When we need to do cross-referencing (like "find all references" to a
method), we compute a set of candidate files from the Bloom index then analyze all candidates using the compiler+index. Computing
the references to java.lang.String in the Trino source is at least twice as fast as in any other tested language server. Although
source analysis produces lots of objects, they are only retained while the source file is being analyzed. So the maximum heap requirement is small.

java-ls currently supports "go to declaration", "find references", "super types" and "sub types". A simple implementation of
code completion is also present, but very early days.
The code in this repo is very largely written using AI, so there are probably lots of improvements in cleanliness and style
to be made.

java-ls does not currently have its own build file importer: instead we rely on the "mbt.json" format that has recently been
introduced as part of the [Metals V2](https://metals-lsp.org/) effort. In order to create an mbt.json file for use with java-ls,
you can simply open the workspace with metals V2 through the [metals-vscode](https://github.com/scalameta/metals-vscode/) extension
from your favourite extension marketplace. The mbt.json file describes the structure of the workspace in a general format that
contains the minimum necessary information to interpret the code correctly.

## A Note of Thanks

This code has been created as a test bed for trying out different ideas during a year-long project on behalf of [Cursor AI](https://cursor.com/) to improve Java support for large code bases. I would like to extend my thanks to Cursor for letting me open-source this
code under MIT license to make it available to others.

Design notes live in [doc/java-ls.md](doc/java-ls.md).

## Prerequisites

- **JDK 25** (`JAVA_HOME` or `java` on `PATH`)
- **Maven 3.9+**

The server uses internal `jdk.compiler` APIs, so a full JDK is required (not a JRE).

## Modules

| Module | Role |
| --- | --- |
| `java-indexing` | Context-free indexing of `.java` / `.class` / jars into an in-memory declaration index |
| `java-ls` | LSP server (stdio) that loads the index and analyzes open files |

## Build

From the repository root:

```bash
mvn package
```

To build only the language server and its dependencies:

```bash
mvn -pl java-ls -am package
```

That produces the shaded runnable jar. The default Maven and Gradle importers (`maven-extractor.jar`, `gradle-extractor.jar`) are resolved as Maven dependencies (`ch.castleridge:maven-extractor` / `ch.castleridge:gradle-extractor`, versions `${maven-extractor.version}` / `${gradle-extractor.version}` in the parent POM). They are not reactor modules. Install or publish them first (sibling repos), then package java-ls:

```bash
# from ../maven-extractor
mvn install

# from ../gradle-extractor
mvn install

# from this repository
mvn -pl java-ls -am package
```

That also copies the resolved artifacts to:

```text
java-ls/target/java-ls.jar
java-ls/target/maven-extractor.jar
java-ls/target/gradle-extractor.jar
```

Run tests with:

```bash
mvn test
```

## Run the language server

The server speaks LSP over **stdio**. Entry point: `ch.castleridge.javals.App`.

```bash
java \
  --add-exports jdk.compiler/com.sun.tools.javac.main=ALL-UNNAMED \
  --add-exports jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED \
  --add-exports jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED \
  --add-exports jdk.compiler/com.sun.tools.javac.comp=ALL-UNNAMED \
  --add-exports jdk.compiler/com.sun.tools.javac.file=ALL-UNNAMED \
  --add-exports jdk.compiler/com.sun.tools.javac.jvm=ALL-UNNAMED \
  --add-exports jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED \
  --add-exports jdk.compiler/com.sun.tools.javac.parser=ALL-UNNAMED \
  --add-opens jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED \
  --add-opens jdk.compiler/com.sun.tools.javac.jvm=ALL-UNNAMED \
  --add-opens jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED \
  -jar java-ls/target/java-ls.jar
```

Clients normally launch this process for you (see below).

### Workspace indexing

On `initialize`, the server looks for an `mbt.json` under the workspace folders. That file describes sources, jars, and classpath layout used to build the index. Without it, indexing is disabled and most semantic features will not work.

## Configuration

Settings are passed by the client in LSP `initialize` → `initializationOptions`, and reference-search settings are also applied from `workspace/didChangeConfiguration` (same object shape; VS Code may nest them under `javals`). Example:

```json
{
  "workspacePath": "/path/to/workspace",
  "referencesCandidateCap": 500,
  "workspaceSymbolCap": 200,
  "identifierIndex": "bloom",
  "indexCache": true,
  "references": {
    "inJars": false,
    "inJdk": false
  },
  "backend": {
    "sourceIndexer": "javac",
    "classIndexer": "asm",
    "compiler": "javac"
  },
  "importers": {
    "maven": "/path/to/maven-extractor.jar"
  },
  "maven": {
    "generatedSourceRules": [
      {
        "pluginKey": "org.antlr:antlr4-maven-plugin",
        "scope": "main",
        "configPath": "outputDirectory",
        "defaultPath": "${project.build.directory}/generated-sources/antlr4"
      },
      {
        "pluginKey": "org.codehaus.modello:modello-maven-plugin",
        "enabled": false
      }
    ]
  }
}
```

| Option | Type | Default | Description |
| --- | --- | --- | --- |
| `workspacePath` | string | first workspace folder (else parent of `mbt.json`) | Root used to resolve relative paths from `mbt.json` |
| `referencesCandidateCap` | number | uncapped (`≤ 0` or omitted) | Max candidate files scanned for find-references after Bloom filtering; open documents and the origin file are always included |
| `workspaceSymbolCap` | number | uncapped (`≤ 0` or omitted) | Max symbols returned by `workspace/symbol`. Blank queries return symbols up to this cap |
| `identifierIndex` | `"bloom"` \| `"inverted"` | `"bloom"` | How per-resource identifier names are stored for candidate lookup (find-references, subtype search). Bloom may false-positive; inverted is exact. **Workspace symbols** (`workspace/symbol`) are advertised only when this is `"inverted"` |
| `mcp` | boolean | `false` | Start a localhost MCP HTTP endpoint on this language-server process. When enabled, the identifier index is forced to `inverted`. The server notifies the client with `javals/mcpEndpoint` (`url`, `token`). Requests must present the token as `Authorization: Bearer`, `X-Javals-Mcp-Token`, or `?token=`. |
| `indexCache` | boolean | `true` | Persist indexed dependency jars / JDK modules under `~/.javals/index-cache` and reuse them on later startups |
| `references.inJars` | boolean | `false` | Also search dependency sources jars when finding references |
| `references.inJdk` | boolean | `false` | Also search JDK sources (`src.zip`) when finding references |
| `backend.sourceIndexer` | `"javac"` \| `"ecj"` \| `"turbine"` | `"javac"` | Parser used when indexing sources |
| `backend.classIndexer` | `"asm"` \| `"turbine"` | `"asm"` | Class-file reader used when indexing jars / JRT |
| `backend.compiler` | `"javac"` \| `"ecj"` | `"javac"` | Compiler used when analyzing open files (diagnostics, navigation, etc.) |
| `importers` | object (string values) | `{ "maven": "maven-extractor.jar", "gradle": "gradle-extractor.jar" }` | Free-form map of build-system id → importer script. Every key is run at workspace init and writes `.javals/mbt.json.<id>`; maven and gradle are the shipped default entries (`maven-extractor.jar` and `gradle-extractor.jar` next to `java-ls.jar`). Blank/omitted entries keep defaults. Relative jar paths resolve against the **java-ls install directory** (folder containing `java-ls.jar`); shell importers also run with that directory as cwd. Absolute paths are used as-is. A value ending in `.jar` is run with the server's `java -jar`; any other value is a shell command line. Always receives `<workspace> --output <.javals/mbt.json.<id>>`. |
| `maven.generatedSourceRules` | array of objects | `[]` (seed built-ins only) | Extra / overridden Maven generated-source rules. Full rule objects are appended; entries with `"enabled": false` disable matching built-ins (`pluginKey` required; optional `scope` / `goals` / `configPath` narrow the match). |

In [vscode-javals](https://github.com/tsmaeder/vscode-javals), these map to `javals.references.inJars`, `javals.references.inJdk`, `javals.identifierIndex`, `javals.indexCache`, `javals.backend.sourceIndexer`, `javals.backend.classIndexer`, `javals.backend.compiler`, `javals.importers`, `javals.maven.generatedSourceRules`, and `javals.mcp.enabled`. Changing `references.*`, `referencesCandidateCap`, or `workspaceSymbolCap` takes effect on the next `workspace/didChangeConfiguration` notification. Changing `identifierIndex`, `indexCache`, `backend.*`, `importers`, `maven.generatedSourceRules`, or `mcp` still requires restarting the language server.

When `javals.mcp.enabled` is true, vscode-javals registers the language server's MCP endpoint with the editor. IDE agents can then call `java_status`, `java_search`, `java_outline`, `java_at`, `java_references`, and `java_hierarchy`. Symbol tools take `file` plus 1-based `line` and `column` and return `file:line:col` handles.

## Use with VS Code / Cursor ([vscode-javals](https://github.com/tsmaeder/vscode-javals))

The intended editor client is the sibling **[vscode-javals](https://github.com/tsmaeder/vscode-javals)** extension. It starts `java-ls.jar` over stdio and wires Java LSP features into VS Code or Cursor.

Expected layout for local development:

```text
<parent>/
  java-ls/                 ← this repository
    java-ls/target/java-ls.jar
  vscode-javals/           ← VS Code extension
```

1. Build this project (`mvn -pl java-ls -am package`).
2. In `vscode-javals`, run `npm ci` and `npm run compile`.
3. Open `vscode-javals` in VS Code / Cursor and press **F5** (Extension Development Host).
4. Open a Java workspace that contains `mbt.json`. Opening a `.java` file starts the server.

With default `javals.serverMode: auto`, the extension prefers the shaded jar from this Maven project when present; otherwise it falls back to a jar bundled under `vscode-javals/server/`.

After changing server code, rebuild with Maven and run **JavaLS: Restart Language Server** from the command palette. See the [vscode-javals README](https://github.com/tsmaeder/vscode-javals) for settings (`javals.javaHome`, backends, debug attach, and so on).

## Indexing CLI (optional)

`java-indexing` also ships a shaded CLI for standalone scans (useful for timing / memory experiments):

```bash
mvn -pl java-indexing package
java -jar java-indexing/target/java-indexing-1.0-SNAPSHOT-cli.jar --mbt path/to/mbt.json
```

Other inputs: `--dir <path>`, `--jar <path>`, `--jrt [module]`.

