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

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import org.eclipse.lsp4j.CallHierarchyIncomingCall;
import org.eclipse.lsp4j.CallHierarchyItem;
import org.eclipse.lsp4j.CallHierarchyOutgoingCall;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.TypeHierarchyItem;

import ch.castleridge.javals.ast.SymbolKey;
import ch.castleridge.javals.classpath.ClasspathOrder;
import ch.castleridge.javals.indexing.index.Index;

/**
 * Result of analyzing a single open buffer against the owned AST.
 */
public interface AnalysisSession {

    List<PublishedDiagnostic> diagnostics();

    /**
     * Resolve the symbol at an LSP position in the analyzed source.
     */
    Optional<ResolvedSymbol> resolveAt(Position position);

    List<CompletionItem> complete(CharSequence source, Position position, Index index, ClasspathOrder classpath);

    /**
     * Find references within this unit. For file-local symbols this must be
     * the same session that produced {@code symbol}.
     */
    List<Location> referencesInUnit(ResolvedSymbol symbol);

    /**
     * Find references matching a cross-file {@link SymbolKey}
     * (non-file-local only).
     */
    List<Location> findReferencesTo(SymbolKey key);

    Optional<Location> definitionOf(ResolvedSymbol symbol);

    /**
     * Hover signature and optional javadoc for {@code symbol}.
     */
    Optional<HoverInfo> hoverInfo(ResolvedSymbol symbol);

    /**
     * Root type hierarchy item for the type at {@code position}, if any.
     */
    Optional<TypeHierarchyItem> prepareTypeHierarchy(Position position);

    /**
     * Direct supertypes of {@code item} (extends / implements / implicit
     * Object-Enum-Record), located through attached sources when available.
     */
    List<TypeHierarchyItem> typeHierarchySupertypes(TypeHierarchyItem item);

    /**
     * Direct subtypes of {@code item} discovered by scanning the workspace
     * index (and sealed {@code permits}), resolving each candidate's
     * extends/implements edge against this session's classpath.
     */
    List<TypeHierarchyItem> typeHierarchySubtypes(TypeHierarchyItem item);

    /**
     * Direct subtypes of {@code item} discovered by scanning the workspace
     * index (and sealed {@code permits}). Each candidate's inheritance edge
     * is resolved with {@code classPathFor.apply(candidateSourceUri)} so
     * reverse dependents on other compile classpaths are included when they
     * actually see this target.
     */
    List<TypeHierarchyItem> typeHierarchySubtypes(
            TypeHierarchyItem item, Function<String, ClasspathOrder> classPathFor);

    /**
     * Root call hierarchy item for the method/constructor at {@code position}.
     */
    Optional<CallHierarchyItem> prepareCallHierarchy(Position position);

    /**
     * Direct outgoing calls from {@code item}'s method body in this unit.
     */
    List<CallHierarchyOutgoingCall> outgoingCalls(CallHierarchyItem item);

    /**
     * Keys to match for incoming call hierarchy on {@code key}: the key itself
     * plus methods it overrides when the method is declared in this unit.
     */
    List<SymbolKey> callHierarchyMatchKeys(SymbolKey key);

    /**
     * Call sites in this unit targeting any of {@code keys}, grouped by
     * enclosing callable (incoming call hierarchy edges).
     */
    List<CallHierarchyIncomingCall> incomingCallsInUnit(Collection<SymbolKey> keys);

    /**
     * True when the session has a usable attributed AST.
     */
    boolean isUsable();
}
