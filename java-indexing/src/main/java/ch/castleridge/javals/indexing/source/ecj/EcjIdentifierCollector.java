/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.source.ecj;

import static org.eclipse.jdt.internal.compiler.parser.TerminalToken.TokenNameEOF;
import static org.eclipse.jdt.internal.compiler.parser.TerminalToken.TokenNameIdentifier;

import java.util.HashSet;
import java.util.Set;

import org.eclipse.jdt.core.compiler.InvalidInputException;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.parser.Scanner;
import org.eclipse.jdt.internal.compiler.parser.TerminalToken;

/**
 * Lexes source (including method bodies) and collects every identifier token
 * for the identifier index. Used with diet parse, which does not build
 * statement ASTs.
 */
final class EcjIdentifierCollector {

    private EcjIdentifierCollector() {}

    static Set<String> collect(char[] source) {
        Set<String> names = new HashSet<>();
        if (source == null || source.length == 0) return names;

        Scanner scanner = new Scanner(
                false /*tokenizeComments*/,
                false /*tokenizeWhiteSpace*/,
                false /*checkNonExternalizedStringLiterals*/,
                ClassFileConstants.JDK25,
                null /*taskTags*/,
                null /*taskPriorities*/,
                true /*taskCaseSensitive*/);
        scanner.setSource(source);

        try {
            for (;;) {
                TerminalToken token = scanner.getNextToken();
                if (token == TokenNameEOF) break;
                if (token == TokenNameIdentifier) {
                    char[] id = scanner.getCurrentTokenSource();
                    if (id != null && id.length > 0) {
                        names.add(new String(id));
                    }
                }
            }
        } catch (InvalidInputException e) {
            // Best-effort: keep identifiers collected before the bad token.
        }
        return names;
    }
}
