/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.analysis;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.SymbolInformation;

import ch.castleridge.javals.ast.CompilationUnit;
import ch.castleridge.javals.indexing.identifier.IdentifierNameMatcher;

/**
 * Flattens diet-parsed document symbols into workspace {@link SymbolInformation}
 * entries filtered by {@link IdentifierNameMatcher}.
 */
public final class WorkspaceSymbolSupport {

    private WorkspaceSymbolSupport() {}

    /**
     * Collect matching symbols from {@code cu} into {@code out}, stopping once
     * {@code limit} is reached ({@code limit <= 0} means uncapped).
     *
     * @return {@code true} if {@code out} reached {@code limit}
     */
    public static boolean collectMatching(CompilationUnit cu,
                                          String uri,
                                          String query,
                                          int limit,
                                          List<SymbolInformation> out) {
        if (cu == null || out == null) return false;
        List<DocumentSymbol> roots = DocumentSymbolSupport.from(cu);
        for (DocumentSymbol root : roots) {
            if (collect(root, uri, null, query, limit, out)) {
                return true;
            }
        }
        return false;
    }

    private static boolean collect(DocumentSymbol symbol,
                                   String uri,
                                   String containerName,
                                   String query,
                                   int limit,
                                   List<SymbolInformation> out) {
        if (symbol == null) return false;
        if (IdentifierNameMatcher.matches(query, symbol.getName())) {
            SymbolInformation info = new SymbolInformation();
            info.setName(symbol.getName());
            info.setKind(symbol.getKind());
            info.setTags(symbol.getTags());
            info.setContainerName(containerName);
            info.setLocation(new Location(uri, symbol.getSelectionRange() != null
                    ? symbol.getSelectionRange()
                    : symbol.getRange()));
            out.add(info);
            if (limit > 0 && out.size() >= limit) {
                return true;
            }
        }
        List<DocumentSymbol> children = symbol.getChildren();
        if (children == null) return false;
        String childContainer = symbol.getName();
        for (DocumentSymbol child : children) {
            if (collect(child, uri, childContainer, query, limit, out)) {
                return true;
            }
        }
        return false;
    }
}
