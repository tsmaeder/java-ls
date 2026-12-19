/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 */
package ch.castleridge.javals.indexing.source.ecj;

import static org.eclipse.jdt.internal.compiler.parser.TerminalToken.TokenNameEOF;
import static org.eclipse.jdt.internal.compiler.parser.TerminalToken.TokenNameIdentifier;
import static org.eclipse.jdt.internal.compiler.parser.TerminalToken.TokenNameLBRACE;
import static org.eclipse.jdt.internal.compiler.parser.TerminalToken.TokenNameRBRACE;

import java.util.HashSet;
import java.util.Set;

import org.eclipse.jdt.core.compiler.InvalidInputException;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.parser.Scanner;
import org.eclipse.jdt.internal.compiler.parser.TerminalToken;

/**
 * Live ECJ scanner that records identifier names during diet parse.
 *
 * <p>Diet parse character-skips method and initializer bodies. This scanner
 * tokenizes those skipped regions instead, so names that appear only inside
 * bodies still reach the identifier index.
 */
final class EcjIdentifierScanner extends Scanner {

    private final Set<String> identifiers = new HashSet<>();

    EcjIdentifierScanner(CompilerOptions options) {
        super(
                false /*tokenizeComments*/,
                false /*tokenizeWhiteSpace*/,
                false /*checkNonExternalizedStringLiterals*/,
                options.sourceLevel,
                options.complianceLevel,
                options.taskTags,
                options.taskPriorities,
                options.isTaskCaseSensitive,
                options.enablePreviewFeatures);
    }

    Set<String> identifiers() {
        return identifiers;
    }

    /**
     * Collect identifiers from any source the parser did not consume.
     */
    void drainRemaining() {
        this.diet = false;
        try {
            while (getNextToken0() != TokenNameEOF) {
                // Identifiers are recorded by {@link #getNextToken0()}.
            }
        } catch (InvalidInputException e) {
            // Best-effort: keep identifiers collected before the bad token.
        }
    }

    @Override
    protected TerminalToken getNextToken0() throws InvalidInputException {
        if (this.diet) {
            return skipDietBody();
        }
        TerminalToken token = super.getNextToken0();
        recordIdentifier(token);
        return token;
    }

    /**
     * Tokenize a diet-skipped body until the matching closing brace.
     * The opening brace has already been consumed; depth starts at 1.
     * Uses {@code super.getNextToken0()} so parser disambiguation does not
     * run on tokens the parser never sees.
     */
    private TerminalToken skipDietBody() {
        this.diet = false;
        this.wasAcr = false;
        int depth = 1;
        try {
            for (;;) {
                TerminalToken token = super.getNextToken0();
                if (token == TokenNameEOF) {
                    return TokenNameEOF;
                }
                recordIdentifier(token);
                if (token == TokenNameLBRACE) {
                    depth++;
                } else if (token == TokenNameRBRACE) {
                    depth--;
                    if (depth == 0) {
                        return this.currentPosition > this.eofPosition ? TokenNameEOF : TokenNameRBRACE;
                    }
                }
            }
        } catch (InvalidInputException e) {
            this.currentPosition = this.eofPosition + 1;
            return TokenNameEOF;
        }
    }

    private void recordIdentifier(TerminalToken token) {
        if (token != TokenNameIdentifier) return;
        char[] id = getCurrentTokenSource();
        if (id != null && id.length > 0) {
            identifiers.add(new String(id));
        }
    }
}
