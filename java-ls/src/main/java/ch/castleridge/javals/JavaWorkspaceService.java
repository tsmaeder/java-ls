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
package ch.castleridge.javals;

import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.services.WorkspaceService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import ch.castleridge.javals.analysis.AttachedSource;
import ch.castleridge.javals.analysis.WorkspaceSymbolSupport;
import ch.castleridge.javals.ast.CompilationUnit;
import ch.castleridge.javals.indexing.identifier.IdentifierResource;
import ch.castleridge.javals.indexing.index.Index;

/**
 * Workspace Service implementation handling workspace-wide operations
 */
public class JavaWorkspaceService implements WorkspaceService {

    private final JavaLanguageServer server;
    /** Max workspace symbols to return; {@code <= 0} means uncapped. */
    private volatile int workspaceSymbolCap;

    public JavaWorkspaceService(JavaLanguageServer server) {
        this.server = server;
    }

    void setWorkspaceSymbolCap(int workspaceSymbolCap) {
        this.workspaceSymbolCap = workspaceSymbolCap;
    }

    int workspaceSymbolCap() {
        return workspaceSymbolCap;
    }

    @Override
    public void didChangeConfiguration(DidChangeConfigurationParams params) {
        Object settings = params == null ? null : params.getSettings();
        server.applyConfiguration(settings);
    }

    @Override
    public void didChangeWatchedFiles(DidChangeWatchedFilesParams params) {
        if (params == null || params.getChanges() == null || params.getChanges().isEmpty()) {
            return;
        }
        List<FileEvent> javaChanges = new ArrayList<>();
        boolean mbtChanged = false;
        for (FileEvent event : params.getChanges()) {
            if (event == null || event.getUri() == null) continue;
            if (server.isMbtCandidateUri(event.getUri())) {
                mbtChanged = true;
            } else {
                javaChanges.add(event);
            }
        }
        if (mbtChanged) {
            server.scheduleMbtReload();
        }
        if (!javaChanges.isEmpty()) {
            server.getIndexService().onWatchedFilesChanged(javaChanges);
        }
    }

    @Override
    public CompletableFuture<Either<List<? extends SymbolInformation>, List<? extends WorkspaceSymbol>>> symbol(
            WorkspaceSymbolParams params) {
        return CompletableFuture.supplyAsync(() -> Either.forLeft(computeWorkspaceSymbols(params)));
    }

    private List<SymbolInformation> computeWorkspaceSymbols(WorkspaceSymbolParams params) {
        Optional<Index> indexOpt = server.getIndexService().index();
        if (indexOpt.isEmpty()) return List.of();
        Index index = indexOpt.get();
        if (!index.supportsResourcesMatching()) return List.of();

        String query = params == null ? "" : params.getQuery();
        int cap = workspaceSymbolCap;
        List<IdentifierResource> candidates = index.resourcesMatching(query, cap);
        if (candidates.isEmpty()) return List.of();

        Map<String, String> sourceJars = server.getMbtService().sourceJarByBinaryJar();
        JavaTextDocumentService documents = (JavaTextDocumentService) server.getTextDocumentService();
        List<SymbolInformation> out = new ArrayList<>();
        for (IdentifierResource entry : candidates) {
            String candidateUri = resolveJavaUri(entry, sourceJars);
            if (candidateUri == null) continue;
            CompilationUnit cu = documents.compilationUnitForWorkspaceSymbol(candidateUri);
            if (cu == null) continue;
            if (WorkspaceSymbolSupport.collectMatching(cu, candidateUri, query, cap, out)) {
                break;
            }
        }
        return out;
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

    @Override
    public CompletableFuture<Object> executeCommand(ExecuteCommandParams params) {
        server.logMessage(MessageType.Info, "Execute command: " + params.getCommand());
        return CompletableFuture.completedFuture(null);
    }
}
