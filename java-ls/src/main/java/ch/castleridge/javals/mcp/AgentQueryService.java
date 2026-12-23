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
import org.eclipse.lsp4j.TypeHierarchyItem;

import ch.castleridge.javals.JavaLanguageServer;
import ch.castleridge.javals.JavaTextDocumentService;
import ch.castleridge.javals.MbtService;
import ch.castleridge.javals.ReferenceCandidateSearch;
import ch.castleridge.javals.ReferenceSearchScope;
import ch.castleridge.javals.analysis.AnalysisSession;
import ch.castleridge.javals.analysis.AstSignatures;
import ch.castleridge.javals.analysis.DocumentSymbolSupport;
import ch.castleridge.javals.analysis.FileUris;
import ch.castleridge.javals.analysis.HoverInfo;
import ch.castleridge.javals.analysis.JavadocMarkdown;
import ch.castleridge.javals.analysis.ResolvedSymbol;
import ch.castleridge.javals.ast.CompilationUnit;
import ch.castleridge.javals.ast.SymbolKey;
import ch.castleridge.javals.classpath.ClasspathOrder;
import ch.castleridge.javals.indexing.identifier.IdentifierNameMatcher;
import ch.castleridge.javals.indexing.index.Index;
import ch.castleridge.javals.indexing.index.UriCoding;
import ch.castleridge.javals.indexing.model.ClassFileTypeEntry;
import ch.castleridge.javals.indexing.model.FieldEntry;
import ch.castleridge.javals.indexing.model.MethodEntry;
import ch.castleridge.javals.indexing.model.SourceTypeEntry;
import ch.castleridge.javals.indexing.model.Type;
import ch.castleridge.javals.indexing.model.TypeDeclKind;
import ch.castleridge.javals.indexing.model.TypeEntry;
import ch.castleridge.javals.indexing.model.TypeRef;

/**
 * Name-first workspace queries for the editor MCP tools.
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

    public String search(String query, Integer limit, boolean inJars, boolean inJdk) {
        String warming = warmingHint();
        if (warming != null && server.getIndexService().index().isEmpty()) {
            return warming;
        }
        Index index = server.getIndexService().index().orElse(null);
        if (index == null) {
            return warming == null ? "no matches: index is not available" : warming;
        }
        int cap = cap(limit);
        String q = query == null ? "" : query.trim();
        List<Hit> hits = new ArrayList<>();
        String packageJvm = q.replace('.', '/');
        if (!q.isEmpty() && index.hasPackage(packageJvm)) {
            for (TypeEntry entry : index.listPackage(packageJvm, false)) {
                if (!inScope(entry, inJars, inJdk)) continue;
                hits.add(Hit.type(entry));
                if (hits.size() >= cap) break;
            }
        }
        for (TypeEntry entry : index.all()) {
            if (hits.size() >= cap) break;
            if (!inScope(entry, inJars, inJdk)) continue;
            String simple = simpleName(entry.jvmName());
            String qualified = dottedName(entry.jvmName());
            if (q.isEmpty() || IdentifierNameMatcher.matches(q, simple)
                    || qualified.toLowerCase(Locale.ROOT).contains(q.toLowerCase(Locale.ROOT))) {
                Hit typeHit = Hit.type(entry);
                if (hits.stream().noneMatch(existing -> existing.sameSymbol(typeHit))) {
                    hits.add(typeHit);
                }
            }
            if (!q.isEmpty()) {
                for (FieldEntry field : entry.fields()) {
                    if (field != null && IdentifierNameMatcher.matches(q, field.name())) {
                        hits.add(Hit.field(entry, field));
                    }
                }
                for (MethodEntry method : entry.methods()) {
                    if (method != null && IdentifierNameMatcher.matches(q, displayMethodName(method))) {
                        hits.add(Hit.method(entry, method));
                    }
                }
            }
            if (hits.size() >= cap) break;
        }
        if (hits.isEmpty()) {
            return noMatches(warming, "no matches for " + (q.isEmpty() ? "<blank query>" : q));
        }
        StringBuilder out = new StringBuilder();
        int shown = Math.min(cap, hits.size());
        for (int i = 0; i < shown; i++) {
            if (i > 0) out.append('\n');
            out.append(formatHit(hits.get(i)));
        }
        if (hits.size() > shown) {
            out.append("\ntruncated: ").append(hits.size() - shown).append(" more; raise limit");
        }
        return out.toString();
    }

    public String typeOutline(String name, boolean inJars, boolean inJdk) {
        String warming = warmingHint();
        Index index = server.getIndexService().index().orElse(null);
        if (index == null) {
            return warming == null ? "no matches: index is not available" : warming;
        }
        List<TypeEntry> matches = findTypes(index, name, inJars, inJdk);
        if (matches.isEmpty()) {
            return noMatches(warming, "no matches for type " + name);
        }
        if (ambiguousTypes(matches)) {
            return candidates(matches);
        }
        StringBuilder out = new StringBuilder();
        Set<String> seen = new LinkedHashSet<>();
        for (TypeEntry entry : matches) {
            if (!seen.add(entry.jvmName())) continue;
            if (out.length() > 0) out.append("\n\n");
            out.append(formatType(entry));
        }
        return out.toString();
    }

    public String resolve(String name, String contextFile, boolean inJars, boolean inJdk) {
        Resolved resolved = resolveSymbol(name, contextFile, inJars, inJdk);
        if (resolved.message != null) return resolved.message;
        StringBuilder out = new StringBuilder();
        out.append(resolved.qualifiedName).append('\n');
        out.append("kind: ").append(resolved.kind).append('\n');
        for (TargetView view : resolved.views) {
            out.append("target: ").append(view.targetId).append('\n');
            if (view.location != null) {
                out.append("file: ").append(view.location).append('\n');
            }
            if (view.signature != null && !view.signature.isBlank()) {
                out.append("signature: ").append(view.signature).append('\n');
            }
            if (view.javadoc != null && !view.javadoc.isBlank()) {
                out.append(view.javadoc).append('\n');
            }
        }
        return out.toString().stripTrailing();
    }

    public String references(String name, String contextFile, Integer limit, Integer offset,
                             boolean inJars, boolean inJdk) {
        Resolved resolved = resolveSymbol(name, contextFile, inJars, inJdk);
        if (resolved.message != null) return resolved.message;
        if (resolved.symbol == null || resolved.session == null) {
            return "no matches: could not resolve " + name;
        }
        List<LabeledLocation> locations = findReferences(resolved, inJars, inJdk);
        return formatLocations(locations, cap(limit), offset == null ? 0 : Math.max(0, offset));
    }

    public String hierarchy(String name, String direction, String contextFile,
                            boolean inJars, boolean inJdk) {
        String dir = direction == null ? "" : direction.trim().toLowerCase(Locale.ROOT);
        Resolved resolved = resolveSymbol(name, contextFile, inJars, inJdk);
        if (resolved.message != null) return resolved.message;
        return switch (dir) {
            case "supertypes", "subtypes" -> typeHierarchy(resolved, dir);
            case "callers", "callees" -> callHierarchy(resolved, dir, inJars, inJdk);
            default -> "error: direction must be supertypes, subtypes, callers, or callees";
        };
    }

    private String typeHierarchy(Resolved resolved, String direction) {
        if (resolved.position == null || resolved.session == null) {
            return "no matches: type hierarchy needs a resolved type";
        }
        Optional<TypeHierarchyItem> root = resolved.session.prepareTypeHierarchy(resolved.position);
        if (root.isEmpty()) {
            return "no matches: " + resolved.qualifiedName + " is not a type";
        }
        List<TypeHierarchyItem> items = "supertypes".equals(direction)
                ? resolved.session.typeHierarchySupertypes(root.get())
                : resolved.session.typeHierarchySubtypes(root.get(), server.getMbtService()::classPathFor);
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

    private String callHierarchy(Resolved resolved, String direction, boolean inJars, boolean inJdk) {
        if (resolved.position == null || resolved.session == null) {
            return "no matches: call hierarchy needs a resolved method";
        }
        Optional<CallHierarchyItem> root = resolved.session.prepareCallHierarchy(resolved.position);
        if (root.isEmpty()) {
            return "no matches: " + resolved.qualifiedName + " is not a method";
        }
        StringBuilder out = new StringBuilder();
        if ("callees".equals(direction)) {
            List<CallHierarchyOutgoingCall> calls = resolved.session.outgoingCalls(root.get());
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
        SymbolKey key = resolved.symbol.key();
        List<SymbolKey> matchKeys = resolved.session.callHierarchyMatchKeys(key);
        if (matchKeys == null || matchKeys.isEmpty()) matchKeys = List.of(key);
        ReferenceSearchScope scope = new ReferenceSearchScope(inJars, inJdk);
        Index index = server.getIndexService().index().orElse(null);
        ReferenceCandidateSearch.Result search = ReferenceCandidateSearch.find(
                index,
                key,
                resolved.uri,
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
            String target = null;
            out.append(line);
            if (target != null) {
                // kept for format stability
            }
        }
        return out.toString();
    }

    private List<LabeledLocation> findReferences(Resolved resolved, boolean inJars, boolean inJdk) {
        List<LabeledLocation> out = new ArrayList<>();
        ResolvedSymbol symbol = resolved.symbol;
        AnalysisSession session = resolved.session;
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
                resolved.uri,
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
            String id = labeled.target + "|" + labeled.pathLine + "|" + labeled.snippet;
            if (seen.add(id)) out.add(labeled);
        }
        return out;
    }

    private Resolved resolveSymbol(String name, String contextFile, boolean inJars, boolean inJdk) {
        String warming = warmingHint();
        Index index = server.getIndexService().index().orElse(null);
        if (index == null) {
            return Resolved.error(warming == null ? "no matches: index is not available" : warming);
        }
        ParsedName parsed = ParsedName.parse(name);
        if (parsed == null) {
            return Resolved.error("error: name is required");
        }
        List<Hit> hits = findNamedSymbols(index, parsed, inJars, inJdk);
        if (contextFile != null && !contextFile.isBlank()) {
            hits = filterByContext(hits, contextFile);
        }
        if (hits.isEmpty()) {
            return Resolved.error(noMatches(warming, "no matches for " + name));
        }
        if (hits.size() > 1 && !parsed.qualified) {
            return Resolved.error(candidateHits(hits));
        }
        if (ambiguousHits(hits)) {
            return Resolved.error(candidateHits(hits));
        }
        Hit hit = hits.get(0);
        String uri = navigableUri(hit.entry);
        JavaTextDocumentService docs = documents();
        CompilationUnit cu = uri == null ? null : docs.compilationUnitForQuery(uri);
        Position position = positionOf(cu, hit);
        AnalysisSession session = uri == null ? null : docs.sessionForQuery(uri);
        ResolvedSymbol symbol = null;
        if (session != null && session.isUsable() && position != null) {
            symbol = session.resolveAt(position).orElse(null);
        }
        List<TargetView> views = targetViews(hit, session, symbol);
        return new Resolved(null, hit.displayName(), hit.kind(), uri, position, session, symbol, views);
    }

    private List<TargetView> targetViews(Hit hit, AnalysisSession session, ResolvedSymbol symbol) {
        List<TargetView> views = new ArrayList<>();
        Map<String, MbtService.Target> targets = server.getMbtService().targets();
        HoverInfo hover = session != null && symbol != null
                ? session.hoverInfo(symbol).orElse(null)
                : null;
        String signature = hover != null ? hover.signature() : hit.signature();
        String javadoc = hover != null && hover.hasJavadoc()
                ? JavadocMarkdown.toMarkdown(hover.javadoc())
                : null;
        Location definition = session != null && symbol != null
                ? session.definitionOf(symbol).orElse(null)
                : null;
        String location = definition != null
                ? formatLocation(definition.getUri(), definition.getRange())
                : formatHitLocation(hit);
        if (targets.isEmpty()) {
            views.add(new TargetView("workspace", location, signature, javadoc));
            return views;
        }
        Set<String> seenWinners = new LinkedHashSet<>();
        for (MbtService.Target target : targets.values()) {
            TypeEntry winner = target.classpath().pick(
                    server.getIndexService().index().orElseThrow().getAll(hit.entry.jvmName()),
                    TypeEntry::sourceUri);
            if (winner == null) continue;
            String winnerKey = winner.sourceUri() + "|" + winner.resourceUri();
            if (!seenWinners.add(target.id() + "|" + winnerKey) && views.stream().anyMatch(v -> v.targetId.equals(target.id()))) {
                continue;
            }
            if (!FileUris.sameFile(winner.resourceUri(), hit.entry.resourceUri())
                    && !Objects.equals(winner.sourceUri(), hit.entry.sourceUri())
                    && hit.entry.jvmName().equals(winner.jvmName())
                    && hit.memberName == null) {
                views.add(new TargetView(target.id(), formatTypeLocation(winner),
                        dottedName(winner.jvmName()), null));
                continue;
            }
            if (target.classpath().contains(hit.entry.sourceUri())
                    || target.classpath() == ClasspathOrder.UNRESTRICTED) {
                views.add(new TargetView(target.id(), location, signature, javadoc));
            }
        }
        if (views.isEmpty()) {
            views.add(new TargetView("workspace", location, signature, javadoc));
        }
        return views;
    }

    private List<Hit> findNamedSymbols(Index index, ParsedName parsed, boolean inJars, boolean inJdk) {
        List<Hit> hits = new ArrayList<>();
        if (parsed.member == null) {
            for (TypeEntry entry : findTypes(index, parsed.owner, inJars, inJdk)) {
                hits.add(Hit.type(entry));
            }
            if (hits.isEmpty() && !parsed.owner.contains(".")) {
                for (TypeEntry entry : index.all()) {
                    if (!inScope(entry, inJars, inJdk)) continue;
                    for (FieldEntry field : entry.fields()) {
                        if (field != null && parsed.owner.equals(field.name())) {
                            hits.add(Hit.field(entry, field));
                        }
                    }
                    for (MethodEntry method : entry.methods()) {
                        if (method != null && methodMatches(method, parsed.owner, parsed.signature)) {
                            hits.add(Hit.method(entry, method));
                        }
                    }
                }
            }
            return hits;
        }
        Iterable<TypeEntry> owners = parsed.owner == null || parsed.owner.isBlank()
                ? index.all()
                : findTypes(index, parsed.owner, inJars, inJdk);
        for (TypeEntry entry : owners) {
            if (!inScope(entry, inJars, inJdk)) continue;
            for (FieldEntry field : entry.fields()) {
                if (field != null && parsed.member.equals(field.name()) && parsed.signature == null) {
                    hits.add(Hit.field(entry, field));
                }
            }
            for (MethodEntry method : entry.methods()) {
                if (method != null && methodMatches(method, parsed.member, parsed.signature)) {
                    hits.add(Hit.method(entry, method));
                }
            }
        }
        return hits;
    }

    private List<TypeEntry> findTypes(Index index, String name, boolean inJars, boolean inJdk) {
        if (name == null || name.isBlank()) return List.of();
        String trimmed = name.trim();
        List<TypeEntry> direct = lookupJvmName(index, trimmed.replace('.', '/'), inJars, inJdk);
        if (!direct.isEmpty()) return direct;
        List<TypeEntry> simple = new ArrayList<>();
        for (TypeEntry entry : index.all()) {
            if (!inScope(entry, inJars, inJdk)) continue;
            if (simpleName(entry.jvmName()).equals(trimmed)
                    || dottedName(entry.jvmName()).equals(trimmed)) {
                simple.add(entry);
            }
        }
        return simple;
    }

    private boolean inScope(TypeEntry entry, boolean inJars, boolean inJdk) {
        if (entry == null) return false;
        String uri = entry.resourceUri();
        if (uri == null) return false;
        boolean attached = server.getMbtService().isAttachedSource(uri);
        boolean jdk = uri.contains("/lib/src.zip") || uri.startsWith("jrt:")
                || (entry.sourceUri() != null && entry.sourceUri().startsWith("jrt:"));
        if (jdk) return inJdk;
        if (attached || uri.startsWith("jar:")) return inJars;
        return uri.endsWith(".java") || uri.endsWith(".kt")
                || (entry instanceof SourceTypeEntry);
    }

    private boolean ambiguousTypes(List<TypeEntry> matches) {
        Set<String> names = new LinkedHashSet<>();
        for (TypeEntry entry : matches) {
            names.add(entry.jvmName());
        }
        return names.size() > 1;
    }

    private boolean ambiguousHits(List<Hit> hits) {
        Set<String> keys = new LinkedHashSet<>();
        for (Hit hit : hits) {
            keys.add(hit.displayName() + "|" + hit.signature());
        }
        return keys.size() > 1;
    }

    private List<Hit> filterByContext(List<Hit> hits, String contextFile) {
        Path context = resolveContext(contextFile);
        if (context == null) return hits;
        String uri = context.toUri().toString();
        ClasspathOrder classpath = server.getMbtService().classPathFor(uri);
        List<Hit> visible = new ArrayList<>();
        for (Hit hit : hits) {
            if (classpath.contains(hit.entry.sourceUri())) {
                visible.add(hit);
            }
        }
        return visible.isEmpty() ? hits : visible;
    }

    private Path resolveContext(String contextFile) {
        try {
            Path path = Path.of(contextFile);
            if (!path.isAbsolute() && server.workspacePath() != null) {
                path = server.workspacePath().resolve(path);
            }
            return path.toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private String formatType(TypeEntry entry) {
        StringBuilder out = new StringBuilder();
        out.append(dottedName(entry.jvmName())).append('\n');
        out.append("kind: ").append(kindOf(entry)).append('\n');
        out.append("file: ").append(formatTypeLocation(entry)).append('\n');
        if (entry.superRef() != null) {
            out.append("extends: ").append(AstSignatures.typeString(entry.superRef())).append('\n');
        }
        if (entry.interfaceRefs().length > 0) {
            out.append("implements:");
            for (Type iface : entry.interfaceRefs()) {
                out.append(' ').append(AstSignatures.typeString(iface));
            }
            out.append('\n');
        }
        if (entry.fields().length > 0) {
            out.append("fields:\n");
            for (FieldEntry field : entry.fields()) {
                if (field == null) continue;
                out.append("  ").append(AstSignatures.typeString(field.type()))
                        .append(' ').append(field.name()).append('\n');
            }
        }
        if (entry.methods().length > 0) {
            out.append("methods:\n");
            for (MethodEntry method : entry.methods()) {
                if (method == null) continue;
                out.append("  ").append(AstSignatures.method(method)).append('\n');
            }
        }
        String[] nested = entry.innerTypeJvmNames();
        if (nested != null && nested.length > 0) {
            out.append("nested:\n");
            for (String name : nested) {
                if (name == null || name.isBlank()) continue;
                out.append("  ").append(dottedName(name)).append('\n');
            }
        }
        List<TypeEntry> duplicates = server.getIndexService().index()
                .map(index -> index.getAll(entry.jvmName()))
                .orElse(List.of());
        if (duplicates.size() > 1) {
            out.append("duplicates:\n");
            for (TypeEntry duplicate : duplicates) {
                if (duplicate == null) continue;
                out.append("  ").append(formatTypeLocation(duplicate)).append('\n');
            }
        }
        return out.toString().stripTrailing();
    }

    private String formatHit(Hit hit) {
        return hit.displayName() + " " + hit.kind() + " " + formatHitLocation(hit)
                + (hit.signature() == null || hit.signature().isBlank() ? "" : " " + hit.signature());
    }

    private String formatHitLocation(Hit hit) {
        return formatTypeLocation(hit.entry);
    }

    private String formatTypeLocation(TypeEntry entry) {
        String uri = navigableUri(entry);
        CompilationUnit cu = uri == null ? null : documents().compilationUnitForQuery(uri);
        Position position = positionOf(cu, Hit.type(entry));
        return formatLocation(uri == null ? entry.resourceUri() : uri,
                position == null ? null : new Range(position, position));
    }

    private String navigableUri(TypeEntry entry) {
        String uri = entry.resourceUri();
        if (uri != null && (uri.endsWith(".java") || uri.endsWith(".kt"))) {
            return documents().preferOpenUri(uri);
        }
        return uri;
    }

    private Position positionOf(CompilationUnit cu, Hit hit) {
        if (cu == null) return new Position(0, 0);
        List<DocumentSymbol> roots = DocumentSymbolSupport.from(cu);
        DocumentSymbol found = findSymbol(roots, hit);
        if (found == null) return new Position(0, 0);
        Range range = found.getSelectionRange() != null ? found.getSelectionRange() : found.getRange();
        return range == null ? new Position(0, 0) : range.getStart();
    }

    private DocumentSymbol findSymbol(List<DocumentSymbol> symbols, Hit hit) {
        if (symbols == null) return null;
        for (DocumentSymbol symbol : symbols) {
            if (symbol == null) continue;
            if (hit.memberName == null && simpleName(hit.entry.jvmName()).equals(symbol.getName())) {
                return symbol;
            }
            if (hit.memberName != null && hit.memberName.equals(symbol.getName())
                    && (hit.signature == null || signatureMatches(symbol, hit.signature))) {
                return symbol;
            }
            DocumentSymbol nested = findSymbol(symbol.getChildren(), hit);
            if (nested != null) return nested;
        }
        return null;
    }

    private static boolean signatureMatches(DocumentSymbol symbol, String signature) {
        String detail = symbol.getDetail();
        return detail == null || signature == null || detail.contains(signature) || signature.contains(symbol.getName());
    }

    private LabeledLocation label(Location location) {
        String uri = location == null ? null : UriCoding.decode(location.getUri());
        String pathLine = formatLocation(uri, location == null ? null : location.getRange());
        String snippet = snippet(uri, location);
        return new LabeledLocation(targetId(uri), pathLine, snippet);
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
            out.append(hit.pathLine);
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

    String formatLocation(String uri, Range range) {
        String path = displayPath(uri);
        int line = range == null || range.getStart() == null ? 1 : range.getStart().getLine() + 1;
        return path + ":" + line;
    }

    private String displayPath(String uri) {
        if (uri == null || uri.isBlank()) return "<unknown>";
        String decoded = UriCoding.decode(uri);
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

    private String targetId(String uri) {
        if (uri == null) return null;
        return server.getMbtService().targetFor(UriCoding.decode(uri))
                .map(MbtService.Target::id)
                .orElse(null);
    }

    private String candidates(List<TypeEntry> matches) {
        StringBuilder out = new StringBuilder("ambiguous name; retry with a qualified name:\n");
        Set<String> seen = new LinkedHashSet<>();
        for (TypeEntry entry : matches) {
            String line = dottedName(entry.jvmName()) + " " + kindOf(entry) + " " + formatTypeLocation(entry);
            if (seen.add(line)) out.append(line).append('\n');
        }
        return out.toString().stripTrailing();
    }

    private String candidateHits(List<Hit> hits) {
        StringBuilder out = new StringBuilder("ambiguous name; retry with a qualified name or signature:\n");
        Set<String> seen = new LinkedHashSet<>();
        for (Hit hit : hits) {
            String line = formatHit(hit);
            if (seen.add(line)) out.append(line).append('\n');
        }
        return out.toString().stripTrailing();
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

    private List<TypeEntry> lookupJvmName(Index index, String jvmName, boolean inJars, boolean inJdk) {
        List<TypeEntry> found = new ArrayList<>();
        String candidate = jvmName;
        while (candidate != null && !candidate.isBlank()) {
            for (TypeEntry entry : index.getAll(candidate)) {
                if (inScope(entry, inJars, inJdk)) found.add(entry);
            }
            if (!found.isEmpty()) return found;
            int slash = candidate.lastIndexOf('/');
            if (slash < 0) break;
            candidate = candidate.substring(0, slash) + "$" + candidate.substring(slash + 1);
        }
        return found;
    }

    private static String noMatches(String warming, String message) {
        if (warming != null) return warming + "\n" + message;
        return message;
    }

    private static int cap(Integer limit) {
        if (limit == null || limit <= 0) return DEFAULT_LIMIT;
        return Math.min(limit, 500);
    }

    private static String simpleName(String jvmName) {
        if (jvmName == null) return "";
        int slash = jvmName.lastIndexOf('/');
        String simple = slash < 0 ? jvmName : jvmName.substring(slash + 1);
        int dollar = simple.lastIndexOf('$');
        return dollar < 0 ? simple : simple.substring(dollar + 1);
    }

    static String dottedName(String jvmName) {
        if (jvmName == null) return "";
        return jvmName.replace('/', '.').replace('$', '.');
    }

    private static String kindOf(TypeEntry entry) {
        if (entry instanceof SourceTypeEntry source && source.declKind() != TypeDeclKind.UNKNOWN) {
            return source.declKind().name().toLowerCase(Locale.ROOT);
        }
        int modifiers = entry instanceof ClassFileTypeEntry cf ? cf.modifiers()
                : entry instanceof SourceTypeEntry src ? src.modifiers() : 0;
        if ((modifiers & 0x2000) != 0) return "annotation";
        if ((modifiers & 0x4000) != 0) return "enum";
        if ((modifiers & 0x0200) != 0) return "interface";
        return "class";
    }

    private static String displayMethodName(MethodEntry method) {
        return "<init>".equals(method.name()) ? simpleGuess(method) : method.name();
    }

    private static String simpleGuess(MethodEntry method) {
        return method.name();
    }

    private static boolean methodMatches(MethodEntry method, String name, String signature) {
        String methodName = "<init>".equals(method.name()) ? name : method.name();
        boolean nameOk = "<init>".equals(method.name())
                ? true
                : name.equals(method.name());
        if (!"<init>".equals(method.name()) && !name.equals(method.name())) {
            return false;
        }
        if ("<init>".equals(method.name()) && name != null && !name.isBlank()
                && !"<init>".equals(name) && !name.equals(method.name())) {
            // constructor queried by type simple name handled elsewhere
        }
        if (!nameOk && !"<init>".equals(method.name())) return false;
        if (!"<init>".equals(method.name()) && !name.equals(method.name())) return false;
        if (signature == null || signature.isBlank()) {
            return "<init>".equals(method.name()) ? "<init>".equals(name) || name.equals(method.name())
                    : name.equals(method.name());
        }
        return signatureCompatible(method, signature);
    }

    private static boolean signatureCompatible(MethodEntry method, String signature) {
        String normalized = signature.replace(" ", "");
        String actual = AstSignatures.method(method).replace(" ", "");
        if (actual.equals(normalized) || actual.endsWith(normalized) || normalized.endsWith(actual)) {
            return true;
        }
        int open = normalized.indexOf('(');
        int close = normalized.lastIndexOf(')');
        if (open < 0 || close < open) return false;
        String params = normalized.substring(open + 1, close);
        Type[] types = method.paramTypes();
        if (params.isEmpty()) return types.length == 0;
        String[] parts = params.split(",");
        if (parts.length != types.length) return false;
        for (int i = 0; i < parts.length; i++) {
            String expected = parts[i];
            String actualType = AstSignatures.typeString(types[i]).replace(" ", "");
            String simple = actualType;
            int dot = simple.lastIndexOf('.');
            if (dot >= 0) simple = simple.substring(dot + 1);
            if (!actualType.equals(expected) && !simple.equals(expected)
                    && !actualType.endsWith("." + expected)) {
                return false;
            }
        }
        return true;
    }

    private JavaTextDocumentService documents() {
        return (JavaTextDocumentService) server.getTextDocumentService();
    }

    private record Hit(TypeEntry entry, String memberName, String signature, String kind) {
        static Hit type(TypeEntry entry) {
            return new Hit(entry, null, AgentQueryService.dottedName(entry.jvmName()), kindOf(entry));
        }

        static Hit field(TypeEntry owner, FieldEntry field) {
            return new Hit(owner, field.name(),
                    AstSignatures.typeString(field.type()) + " " + field.name(), "field");
        }

        static Hit method(TypeEntry owner, MethodEntry method) {
            String name = "<init>".equals(method.name()) ? simpleName(owner.jvmName()) : method.name();
            return new Hit(owner, name, AstSignatures.method(method),
                    "<init>".equals(method.name()) ? "constructor" : "method");
        }

        String displayName() {
            String type = AgentQueryService.dottedName(entry.jvmName());
            return memberName == null ? type : type + "." + memberName;
        }

        boolean sameSymbol(Hit other) {
            return other != null
                    && Objects.equals(entry.jvmName(), other.entry.jvmName())
                    && Objects.equals(entry.sourceUri(), other.entry.sourceUri())
                    && Objects.equals(memberName, other.memberName)
                    && Objects.equals(signature, other.signature);
        }
    }

    private record ParsedName(String owner, String member, String signature, boolean qualified) {
        static ParsedName parse(String raw) {
            if (raw == null || raw.isBlank()) return null;
            String text = raw.trim();
            String signature = null;
            int open = text.indexOf('(');
            if (open >= 0) {
                signature = text.substring(open);
                text = text.substring(0, open);
            }
            boolean qualified = text.contains(".");
            int lastDot = text.lastIndexOf('.');
            if (lastDot < 0) {
                return new ParsedName(signature == null ? text : "", signature == null ? null : text, signature, false);
            }
            String owner = text.substring(0, lastDot);
            String member = text.substring(lastDot + 1);
            if (signature != null) {
                return new ParsedName(owner, member, signature, true);
            }
            return new ParsedName(text, null, null, true);
        }
    }

    private record Resolved(String message, String qualifiedName, String kind, String uri,
                            Position position, AnalysisSession session, ResolvedSymbol symbol,
                            List<TargetView> views) {
        static Resolved error(String message) {
            return new Resolved(message, null, null, null, null, null, null, List.of());
        }
    }

    private record TargetView(String targetId, String location, String signature, String javadoc) {}

    private record LabeledLocation(String target, String pathLine, String snippet) {}
}
