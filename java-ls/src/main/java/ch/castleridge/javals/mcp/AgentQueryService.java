/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 */
package ch.castleridge.javals.mcp;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;

import org.eclipse.lsp4j.CallHierarchyIncomingCall;
import org.eclipse.lsp4j.CallHierarchyItem;
import org.eclipse.lsp4j.CallHierarchyOutgoingCall;
import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.SymbolInformation;
import org.eclipse.lsp4j.SymbolKind;
import org.eclipse.lsp4j.TypeHierarchyItem;

import ch.castleridge.javals.JavaLanguageServer;
import ch.castleridge.javals.JavaTextDocumentService;
import ch.castleridge.javals.MbtService;
import ch.castleridge.javals.ReferenceCandidateSearch;
import ch.castleridge.javals.ReferenceSearchScope;
import ch.castleridge.javals.analysis.AnalysisSession;
import ch.castleridge.javals.analysis.AstAnalysisSession;
import ch.castleridge.javals.analysis.AstPositions;
import ch.castleridge.javals.analysis.AstResolvedSymbol;
import ch.castleridge.javals.analysis.AttachedSource;
import ch.castleridge.javals.analysis.DocumentSymbolSupport;
import ch.castleridge.javals.analysis.HoverInfo;
import ch.castleridge.javals.analysis.JavadocMarkdown;
import ch.castleridge.javals.analysis.ResolvedSymbol;
import ch.castleridge.javals.analysis.WorkspaceSymbolSupport;
import ch.castleridge.javals.ast.AstVisitor;
import ch.castleridge.javals.ast.CompilationUnit;
import ch.castleridge.javals.ast.EnumConstantSymbol;
import ch.castleridge.javals.ast.FieldSymbol;
import ch.castleridge.javals.ast.Identifier;
import ch.castleridge.javals.ast.LocalSymbol;
import ch.castleridge.javals.ast.MethodSymbol;
import ch.castleridge.javals.ast.ModuleSymbol;
import ch.castleridge.javals.ast.PackageSymbol;
import ch.castleridge.javals.ast.RecordComponentSymbol;
import ch.castleridge.javals.ast.Symbol;
import ch.castleridge.javals.ast.SymbolKey;
import ch.castleridge.javals.ast.TypeDeclKind;
import ch.castleridge.javals.ast.TypeSymbol;
import ch.castleridge.javals.ast.TypeVarSymbol;
import ch.castleridge.javals.indexing.identifier.IdentifierNameMatcher;
import ch.castleridge.javals.indexing.identifier.IdentifierResource;
import ch.castleridge.javals.indexing.index.Index;
import ch.castleridge.javals.indexing.index.UriCoding;

/**
 * Position-first workspace queries for the editor MCP tools.
 */
public final class AgentQueryService {

    static final int DEFAULT_LIMIT = 50;

    private final JavaLanguageServer server;

    public AgentQueryService(JavaLanguageServer server) {
        this.server = Objects.requireNonNull(server, "server");
    }

    public String status() {
        Index index = server.getIndexService().index().orElse(null);
        boolean mbtLoaded = !server.getMbtService().targets().isEmpty();
        StringBuilder out = new StringBuilder();
        if (index == null) {
            out.append("state: starting\n");
        } else if (server.getIndexService().indexing()) {
            out.append("state: indexing\n");
        } else if (server.getIndexService().indexFailed()) {
            out.append("state: failed\n");
        } else {
            out.append("state: ready\n");
        }
        out.append("mbt: ").append(mbtLoaded ? "loaded" : "missing").append('\n');
        out.append("types: ").append(index == null ? 0 : index.size()).append('\n');
        out.append("entries: ").append(index == null ? 0 : index.entryCount());
        return out.toString();
    }

    public String search(String query, String mode, Integer limit, Integer offset,
                         boolean inJars, boolean inJdk) {
        String warming = warmingHint();
        if (warming != null && server.getIndexService().index().isEmpty()) {
            return warming;
        }
        Index index = server.getIndexService().index().orElse(null);
        if (index == null) {
            return warming == null ? "no matches: index is not available" : warming;
        }
        String q = query == null ? "" : query.trim();
        String searchMode = mode == null || mode.isBlank()
                ? "declarations"
                : mode.trim().toLowerCase(Locale.ROOT);
        return switch (searchMode) {
            case "declarations" -> searchDeclarations(index, q, limit, offset, inJars, inJdk, warming);
            case "mentions" -> searchMentions(index, q, limit, offset, inJars, inJdk, warming);
            default -> "error: mode must be declarations or mentions";
        };
    }

    public String outline(String file, String name) {
        String warming = warmingHint();
        if (warming != null && server.getIndexService().index().isEmpty()) {
            return warming;
        }
        String uri = resolveUri(file);
        if (uri == null) {
            return "error: file is required";
        }
        CompilationUnit cu = documents().compilationUnitForQuery(uri);
        if (cu == null) {
            return "error: cannot read " + file;
        }
        List<DocumentSymbol> roots = DocumentSymbolSupport.from(cu);
        String filter = name == null ? "" : name.trim();
        StringBuilder out = new StringBuilder();
        appendOutline(out, roots, uri, 0, filter);
        if (out.isEmpty()) {
            return noMatches(warming, filter.isEmpty()
                    ? "no matches in " + displayPath(uri)
                    : "no matches for " + filter + " in " + displayPath(uri));
        }
        return out.toString();
    }

    public String at(String file, Integer line, Integer column, boolean javadoc) {
        Bound bound = bind(file, line, column);
        if (bound.message != null) return bound.message;
        StringBuilder out = new StringBuilder();
        out.append("at: ").append(formatLocation(bound.uri, bound.position)).append('\n');
        out.append("name: ").append(bound.symbol.simpleName()).append('\n');
        out.append("kind: ").append(kindOf(bound.symbol)).append('\n');
        HoverInfo hover = bound.session.hoverInfo(bound.symbol).orElse(null);
        if (hover != null && hover.signature() != null && !hover.signature().isBlank()) {
            out.append("signature: ").append(hover.signature()).append('\n');
        }
        Location definition = bound.session.definitionOf(bound.symbol).orElse(null);
        if (definition != null) {
            out.append("definition: ").append(formatLocation(definition.getUri(), definition.getRange())).append('\n');
        }
        String origin = bound.symbol.originResourceUri().orElse(null);
        if (origin != null && !origin.isBlank()) {
            String originPath = displayPath(origin);
            String usePath = displayPath(bound.uri);
            if (!originPath.equals(usePath)) {
                out.append("origin: ").append(originPath).append('\n');
            }
        }
        String target = targetId(bound.uri);
        if (target != null) {
            out.append("target: ").append(target).append('\n');
        }
        if (javadoc && hover != null && hover.hasJavadoc()) {
            out.append(JavadocMarkdown.toMarkdown(hover.javadoc())).append('\n');
        }
        return out.toString().stripTrailing();
    }

    public String references(String file, Integer line, Integer column,
                             Integer limit, Integer offset, boolean inJars, boolean inJdk) {
        Bound bound = bind(file, line, column);
        if (bound.message != null) return bound.message;
        List<LabeledLocation> locations = findReferences(bound, inJars, inJdk);
        return formatLocations(locations, cap(limit), offset == null ? 0 : Math.max(0, offset));
    }

    public String hierarchy(String file, Integer line, Integer column, String direction,
                            boolean inJars, boolean inJdk) {
        String dir = direction == null ? "" : direction.trim().toLowerCase(Locale.ROOT);
        Bound bound = bind(file, line, column);
        if (bound.message != null) return bound.message;
        return switch (dir) {
            case "supertypes", "subtypes" -> typeHierarchy(bound, dir);
            case "callers", "callees" -> callHierarchy(bound, dir, inJars, inJdk);
            default -> "error: direction must be supertypes, subtypes, callers, or callees";
        };
    }

    private String searchDeclarations(Index index, String query, Integer limit, Integer offset,
                                      boolean inJars, boolean inJdk, String warming) {
        if (!index.supportsResourcesMatching()) {
            return "error: declaration search needs the inverted identifier index";
        }
        int cap = cap(limit);
        int from = offset == null ? 0 : Math.max(0, offset);
        int need = from + cap + 1;
        List<SymbolInformation> symbols = new ArrayList<>();
        Map<String, String> sourceJars = server.getMbtService().sourceJarByBinaryJar();
        JavaTextDocumentService docs = documents();
        for (IdentifierResource entry : index.resourcesMatching(query, 0)) {
            if (!inSearchScope(entry, inJars, inJdk)) continue;
            String candidateUri = resolveJavaUri(entry, sourceJars);
            if (candidateUri == null) continue;
            CompilationUnit cu = docs.compilationUnitForQuery(candidateUri);
            if (cu == null) continue;
            if (WorkspaceSymbolSupport.collectMatching(cu, candidateUri, query, need, symbols)) {
                break;
            }
        }
        if (symbols.isEmpty()) {
            return noMatches(warming, "no matches for " + (query.isEmpty() ? "<blank query>" : query));
        }
        return formatPage(formatDeclarations(symbols), from, cap);
    }

    private String searchMentions(Index index, String query, Integer limit, Integer offset,
                                  boolean inJars, boolean inJdk, String warming) {
        String simple = simpleQuery(query);
        if (simple.isEmpty()) {
            return "error: query is required";
        }
        int cap = cap(limit);
        int from = offset == null ? 0 : Math.max(0, offset);
        int need = from + cap + 1;
        List<String> hits = new ArrayList<>();
        Map<String, String> sourceJars = server.getMbtService().sourceJarByBinaryJar();
        JavaTextDocumentService docs = documents();
        for (IdentifierResource entry : index.resourcesContaining(simple)) {
            if (hits.size() >= need) break;
            if (!inSearchScope(entry, inJars, inJdk)) continue;
            String candidateUri = resolveJavaUri(entry, sourceJars);
            if (candidateUri == null) continue;
            CompilationUnit cu = analyzedUnit(docs, candidateUri);
            if (cu == null) continue;
            collectMentions(cu, candidateUri, simple, need, hits);
        }
        if (hits.isEmpty()) {
            return noMatches(warming, "no matches for " + simple);
        }
        return formatPage(hits, from, cap);
    }

    private static CompilationUnit analyzedUnit(JavaTextDocumentService docs, String uri) {
        AnalysisSession session = docs.sessionForQuery(uri);
        if (session instanceof AstAnalysisSession ast && ast.isUsable()) {
            return ast.compilationUnit();
        }
        return docs.compilationUnitForQuery(uri);
    }

    private void collectMentions(CompilationUnit cu, String uri, String simple, int need, List<String> hits) {
        cu.accept(new AstVisitor() {
            @Override
            public void visitIdentifier(Identifier ident) {
                if (hits.size() >= need) return;
                if (ident == null || !simple.equals(ident.name())) return;
                if (ident.range() == null || !ident.range().isPresent()) return;
                Position position = AstPositions.positionAt(cu.source(), ident.range().start());
                hits.add(simple + " " + formatLocation(uri, position));
            }
        });
    }

    private List<String> formatDeclarations(List<SymbolInformation> symbols) {
        List<String> lines = new ArrayList<>();
        for (SymbolInformation symbol : symbols) {
            if (symbol == null || symbol.getLocation() == null) continue;
            StringBuilder line = new StringBuilder();
            line.append(kindName(symbol.getKind())).append(' ').append(symbol.getName());
            if (symbol.getContainerName() != null && !symbol.getContainerName().isBlank()) {
                line.append(" in ").append(symbol.getContainerName());
            }
            line.append(' ').append(formatLocation(symbol.getLocation().getUri(), symbol.getLocation().getRange()));
            lines.add(line.toString());
        }
        return lines;
    }

    private void appendOutline(StringBuilder out, List<DocumentSymbol> symbols, String uri,
                               int depth, String filter) {
        if (symbols == null) return;
        for (DocumentSymbol symbol : symbols) {
            if (symbol == null) continue;
            boolean match = filter.isEmpty()
                    || IdentifierNameMatcher.matches(filter, symbol.getName());
            if (match) {
                if (out.length() > 0) out.append('\n');
                out.append("  ".repeat(depth))
                        .append(kindName(symbol.getKind())).append(' ')
                        .append(symbol.getName()).append(' ')
                        .append(formatLocation(uri, selection(symbol)));
            }
            appendOutline(out, symbol.getChildren(), uri, match || filter.isEmpty() ? depth + 1 : depth, filter);
        }
    }

    private Bound bind(String file, Integer line, Integer column) {
        String warming = warmingHint();
        if (server.getIndexService().index().isEmpty()) {
            return Bound.error(warming == null ? "no matches: index is not available" : warming);
        }
        if (file == null || file.isBlank()) {
            return Bound.error("error: file is required");
        }
        if (line == null || column == null || line < 1 || column < 1) {
            return Bound.error("error: line and column are required and 1-based");
        }
        String uri = resolveUri(file);
        if (uri == null) {
            return Bound.error("error: cannot resolve " + file);
        }
        JavaTextDocumentService docs = documents();
        if (docs.textForQuery(uri) == null && docs.compilationUnitForQuery(uri) == null) {
            return Bound.error("error: cannot read " + file);
        }
        AnalysisSession session = docs.sessionForQuery(uri);
        if (session == null || !session.isUsable()) {
            return Bound.error(noMatches(warming, "no matches: could not analyze " + displayPath(uri)));
        }
        Position position = new Position(line - 1, column - 1);
        Optional<ResolvedSymbol> resolved = session.resolveAt(position);
        if (resolved.isEmpty()) {
            return Bound.error(noMatches(warming, "no matches: no symbol at "
                    + displayPath(uri) + ":" + line + ":" + column));
        }
        return new Bound(null, uri, position, session, resolved.get());
    }

    private String typeHierarchy(Bound bound, String direction) {
        Optional<TypeHierarchyItem> root = bound.session.prepareTypeHierarchy(bound.position);
        if (root.isEmpty()) {
            return "no matches: " + bound.symbol.simpleName() + " is not a type";
        }
        List<TypeHierarchyItem> items = "supertypes".equals(direction)
                ? bound.session.typeHierarchySupertypes(root.get())
                : bound.session.typeHierarchySubtypes(root.get(), server.getMbtService()::classPathFor);
        if (items == null || items.isEmpty()) {
            return "no matches";
        }
        StringBuilder out = new StringBuilder();
        for (TypeHierarchyItem item : items) {
            if (item == null) continue;
            if (out.length() > 0) out.append('\n');
            String target = targetId(item.getUri());
            if (target != null) out.append("target: ").append(target).append(' ');
            out.append(item.getName()).append(' ').append(formatLocation(item.getUri(), item.getSelectionRange()));
        }
        return out.toString();
    }

    private String callHierarchy(Bound bound, String direction, boolean inJars, boolean inJdk) {
        Optional<CallHierarchyItem> root = bound.session.prepareCallHierarchy(bound.position);
        if (root.isEmpty()) {
            return "no matches: " + bound.symbol.simpleName() + " is not a method";
        }
        StringBuilder out = new StringBuilder();
        if ("callees".equals(direction)) {
            List<CallHierarchyOutgoingCall> calls = bound.session.outgoingCalls(root.get());
            if (calls == null || calls.isEmpty()) return "no matches";
            for (CallHierarchyOutgoingCall call : calls) {
                if (call == null || call.getTo() == null) continue;
                if (out.length() > 0) out.append('\n');
                CallHierarchyItem to = call.getTo();
                out.append(to.getName()).append(' ')
                        .append(formatLocation(to.getUri(), to.getSelectionRange()));
            }
            return out.toString();
        }
        SymbolKey key = bound.symbol.key();
        List<SymbolKey> matchKeys = bound.session.callHierarchyMatchKeys(key);
        if (matchKeys == null || matchKeys.isEmpty()) matchKeys = List.of(key);
        ReferenceSearchScope scope = new ReferenceSearchScope(inJars, inJdk);
        Index index = server.getIndexService().index().orElse(null);
        ReferenceCandidateSearch.Result search = ReferenceCandidateSearch.find(
                index,
                key,
                bound.uri,
                server.getMbtService().sourceJarByBinaryJar(),
                server.getMbtService()::classPathFor,
                scope,
                documents().openDocumentUris(),
                documents().referencesCandidateCap());
        Map<String, String> seen = new LinkedHashMap<>();
        JavaTextDocumentService docs = documents();
        for (String candidateUri : search.candidates()) {
            AnalysisSession session = docs.sessionForQuery(candidateUri);
            if (session == null || !session.isUsable()) continue;
            for (CallHierarchyIncomingCall call : session.incomingCallsInUnit(matchKeys)) {
                if (call == null || call.getFrom() == null) continue;
                CallHierarchyItem from = call.getFrom();
                String line = from.getName() + " " + formatLocation(from.getUri(), from.getSelectionRange());
                seen.putIfAbsent(line, line);
            }
        }
        if (seen.isEmpty()) return "no matches";
        for (String line : seen.keySet()) {
            if (out.length() > 0) out.append('\n');
            out.append(line);
        }
        return out.toString();
    }

    private List<LabeledLocation> findReferences(Bound bound, boolean inJars, boolean inJdk) {
        List<LabeledLocation> out = new ArrayList<>();
        ResolvedSymbol symbol = bound.symbol;
        AnalysisSession session = bound.session;
        if (symbol.fileLocal()) {
            for (Location location : session.referencesInUnit(symbol)) {
                out.add(label(location));
            }
            return out;
        }
        SymbolKey key = symbol.key();
        Index index = server.getIndexService().index().orElse(null);
        ReferenceSearchScope scope = new ReferenceSearchScope(inJars, inJdk);
        ReferenceCandidateSearch.Result search = ReferenceCandidateSearch.find(
                index,
                key,
                bound.uri,
                server.getMbtService().sourceJarByBinaryJar(),
                server.getMbtService()::classPathFor,
                scope,
                documents().openDocumentUris(),
                documents().referencesCandidateCap());
        ConcurrentLinkedQueue<String> queue = new ConcurrentLinkedQueue<>(search.candidates());
        List<Location> found = new ArrayList<>();
        String candidate;
        JavaTextDocumentService docs = documents();
        while ((candidate = queue.poll()) != null) {
            AnalysisSession candidateSession = docs.sessionForQuery(candidate);
            if (candidateSession == null || !candidateSession.isUsable()) continue;
            found.addAll(candidateSession.findReferencesTo(key));
        }
        session.definitionOf(symbol).ifPresent(found::add);
        Set<String> seen = new LinkedHashSet<>();
        for (Location location : found) {
            LabeledLocation labeled = label(location);
            String id = labeled.target + "|" + labeled.handle + "|" + labeled.snippet;
            if (seen.add(id)) out.add(labeled);
        }
        return out;
    }

    private boolean inSearchScope(IdentifierResource entry, boolean inJars, boolean inJdk) {
        if (entry == null) return false;
        String sourceUri = entry.sourceUri();
        String path = entry.resourcePath();
        if (path == null) return false;
        if (sourceUri != null && sourceUri.startsWith("jdk:")) return inJdk;
        if (sourceUri != null && sourceUri.startsWith("jar:")) return inJars;
        String uri = entry.resourceUri();
        if (uri != null && server.getMbtService().isAttachedSource(uri)) return inJars;
        return path.endsWith(".java") || path.endsWith(".kt");
    }

    private static String resolveJavaUri(IdentifierResource entry, Map<String, String> sourceJars) {
        if (entry == null) return null;
        String path = entry.resourcePath();
        if (path == null) return null;
        if (path.endsWith(".java")) {
            return entry.resourceUri();
        }
        if (path.endsWith(".class")) {
            return AttachedSource.javaUri(entry.resourceUri(), entry.sourceUri(), sourceJars).orElse(null);
        }
        return null;
    }

    private LabeledLocation label(Location location) {
        String uri = location == null ? null : UriCoding.decode(location.getUri());
        String handle = formatLocation(uri, location == null ? null : location.getRange());
        String snippet = snippet(uri, location);
        return new LabeledLocation(targetId(uri), handle, snippet);
    }

    private String snippet(String uri, Location location) {
        if (uri == null || location == null || location.getRange() == null) return "";
        String text = documents().textForQuery(uri);
        if (text == null) return "";
        int line = location.getRange().getStart().getLine();
        String[] lines = text.split("\n", -1);
        if (line < 0 || line >= lines.length) return "";
        return lines[line].strip();
    }

    private String formatLocations(List<LabeledLocation> locations, int limit, int offset) {
        if (locations.isEmpty()) return "no matches";
        int from = Math.min(offset, locations.size());
        int to = Math.min(locations.size(), from + limit);
        StringBuilder out = new StringBuilder();
        String lastTarget = null;
        for (int i = from; i < to; i++) {
            LabeledLocation hit = locations.get(i);
            if (hit.target != null && !hit.target.equals(lastTarget)) {
                if (out.length() > 0) out.append('\n');
                out.append("target: ").append(hit.target).append('\n');
                lastTarget = hit.target;
            } else if (out.length() > 0) {
                out.append('\n');
            }
            out.append(hit.handle);
            if (hit.snippet != null && !hit.snippet.isBlank()) {
                out.append(": ").append(hit.snippet);
            }
        }
        if (to < locations.size()) {
            out.append("\ntruncated: ").append(locations.size() - to)
                    .append(" more; pass offset=").append(to);
        }
        return out.toString();
    }

    private static String formatPage(List<String> lines, int offset, int limit) {
        int from = Math.min(offset, lines.size());
        int to = Math.min(lines.size(), from + limit);
        StringBuilder out = new StringBuilder();
        for (int i = from; i < to; i++) {
            if (out.length() > 0) out.append('\n');
            out.append(lines.get(i));
        }
        if (to < lines.size()) {
            out.append("\ntruncated: ").append(lines.size() - to)
                    .append(" more; pass offset=").append(to);
        }
        return out.toString();
    }

    private String formatLocation(String uri, Range range) {
        Position start = range == null ? null : range.getStart();
        return formatLocation(uri, start);
    }

    private String formatLocation(String uri, Position position) {
        String path = displayPath(uri);
        int line = position == null ? 1 : position.getLine() + 1;
        int column = position == null ? 1 : position.getCharacter() + 1;
        return path + ":" + line + ":" + column;
    }

    private String displayPath(String uri) {
        if (uri == null || uri.isBlank()) return "<unknown>";
        String decoded = UriCoding.decode(uri);
        if (decoded.startsWith("jar:") || decoded.startsWith("jrt:")) {
            return decoded;
        }
        try {
            Path path = Path.of(URI.create(decoded.contains("://") || decoded.startsWith("file:")
                    ? decoded : Path.of(decoded).toUri().toString()));
            Path workspace = server.workspacePath();
            if (workspace != null && path.startsWith(workspace)) {
                return workspace.relativize(path).toString().replace('\\', '/');
            }
            return path.toString().replace('\\', '/');
        } catch (RuntimeException e) {
            return decoded;
        }
    }

    private String resolveUri(String file) {
        if (file == null || file.isBlank()) return null;
        String trimmed = file.trim();
        String decoded = UriCoding.decode(trimmed);
        if (decoded.startsWith("jar:") || decoded.startsWith("file:") || decoded.startsWith("jrt:")) {
            return decoded;
        }
        try {
            Path path = Path.of(trimmed);
            if (!path.isAbsolute() && server.workspacePath() != null) {
                path = server.workspacePath().resolve(path);
            }
            return path.toAbsolutePath().normalize().toUri().toString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private String targetId(String uri) {
        if (uri == null) return null;
        return server.getMbtService().targetFor(UriCoding.decode(uri))
                .map(MbtService.Target::id)
                .orElse(null);
    }

    private String warmingHint() {
        if (server.getIndexService().index().isEmpty()) {
            return "server_starting: index is not available yet";
        }
        if (server.getIndexService().indexing()) {
            return "server_starting: index is still warming";
        }
        if (server.getIndexService().indexFailed()) {
            return "index_failed: last indexing pass failed";
        }
        if (server.getMbtService().targets().isEmpty()) {
            return "no matches: mbt.json is not loaded";
        }
        return null;
    }

    private static String noMatches(String warming, String message) {
        if (warming != null) return warming + "\n" + message;
        return message;
    }

    private static int cap(Integer limit) {
        if (limit == null || limit <= 0) return DEFAULT_LIMIT;
        return Math.min(limit, 500);
    }

    private static String simpleQuery(String query) {
        if (query == null) return "";
        String text = query.trim();
        int dot = text.lastIndexOf('.');
        return dot < 0 ? text : text.substring(dot + 1);
    }

    private static Range selection(DocumentSymbol symbol) {
        if (symbol.getSelectionRange() != null) return symbol.getSelectionRange();
        return symbol.getRange();
    }

    private static String kindName(SymbolKind kind) {
        if (kind == null) return "symbol";
        return kind.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private static String kindOf(ResolvedSymbol resolved) {
        if (resolved instanceof AstResolvedSymbol ast && ast.symbol() != null) {
            return kindOf(ast.symbol());
        }
        return "symbol";
    }

    private static String kindOf(Symbol symbol) {
        return switch (symbol) {
            case TypeSymbol type -> kindOf(type.kind());
            case MethodSymbol method -> method.constructor() ? "constructor" : "method";
            case FieldSymbol ignored -> "field";
            case RecordComponentSymbol ignored -> "field";
            case EnumConstantSymbol ignored -> "enum constant";
            case LocalSymbol ignored -> "local";
            case PackageSymbol ignored -> "package";
            case TypeVarSymbol ignored -> "type parameter";
            case ModuleSymbol ignored -> "module";
        };
    }

    private static String kindOf(TypeDeclKind kind) {
        if (kind == null) return "class";
        return kind.name().toLowerCase(Locale.ROOT);
    }

    private JavaTextDocumentService documents() {
        return (JavaTextDocumentService) server.getTextDocumentService();
    }

    private record Bound(String message, String uri, Position position,
                         AnalysisSession session, ResolvedSymbol symbol) {
        static Bound error(String message) {
            return new Bound(message, null, null, null, null);
        }
    }

    private record LabeledLocation(String target, String handle, String snippet) {}
}
