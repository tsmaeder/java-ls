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
import static org.eclipse.jdt.internal.compiler.parser.TerminalToken.TokenNameTextBlock;
import static org.eclipse.jdt.internal.compiler.parser.TerminalToken.TokenNameimport;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.jdt.core.compiler.InvalidInputException;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.parser.Scanner;
import org.eclipse.jdt.internal.compiler.parser.TerminalToken;

/**
 * Lexes a source file once into an in-memory token list that can be replayed
 * for diet parse and mined for identifier names.
 */
final class EcjTokenBuffer {

    private final char[] source;
    private final List<EcjToken> tokens;
    private final Set<String> identifiers;

    private EcjTokenBuffer(char[] source, List<EcjToken> tokens, Set<String> identifiers) {
        this.source = source;
        this.tokens = tokens;
        this.identifiers = identifiers;
    }

    static EcjTokenBuffer lex(char[] source) {
        Set<String> identifiers = new HashSet<>();
        List<EcjToken> tokens = new ArrayList<>();
        if (source == null || source.length == 0) {
            return new EcjTokenBuffer(source == null ? new char[0] : source, tokens, identifiers);
        }

        RawScanner scanner = new RawScanner();
        scanner.setSource(source);
        try {
            for (;;) {
                // getNextToken0() promotes 'import' into a restricted-keyword
                // scan and leaves that state sticky unless getNextToken()
                // later clears it. Lexing only calls getNextToken0(), so
                // reset before every token and keep names such as 'to'/'with'
                // as identifiers.
                scanner.resetRestrictedKeywordContext();
                TerminalToken kind = scanner.nextRawToken();
                if (kind == TokenNameEOF) break;
                char[] text = snapshot(scanner, kind);
                tokens.add(new EcjToken(kind, scanner.startPosition, scanner.currentPosition, text));
                if (kind == TokenNameIdentifier) {
                    char[] id = scanner.getCurrentTokenSource();
                    if (id != null && id.length > 0) {
                        identifiers.add(new String(id));
                    }
                }
            }
        } catch (InvalidInputException e) {
            // Best-effort: keep identifiers collected before the bad token.
        }
        return new EcjTokenBuffer(source, tokens, identifiers);
    }

    Set<String> identifiers() {
        return identifiers;
    }

    Scanner newReplayScanner() {
        return new ReplayScanner(source, tokens);
    }

    private static char[] snapshot(Scanner scanner, TerminalToken kind) {
        if (kind == TokenNameTextBlock) {
            return scanner.getCurrentTextBlock();
        }
        if (scanner.withoutUnicodePtr != 0) {
            return scanner.getCurrentTokenSource();
        }
        return null;
    }

    /** Exposes protected {@link Scanner#getNextToken0()} for the one-shot lex pass. */
    private static final class RawScanner extends Scanner {
        RawScanner() {
            super(
                    false /*tokenizeComments*/,
                    false /*tokenizeWhiteSpace*/,
                    false /*checkNonExternalizedStringLiterals*/,
                    ClassFileConstants.JDK25,
                    null /*taskTags*/,
                    null /*taskPriorities*/,
                    true /*taskCaseSensitive*/);
        }

        TerminalToken nextRawToken() throws InvalidInputException {
            return getNextToken0();
        }

        void resetRestrictedKeywordContext() {
            this.scanContext = null;
        }
    }

    /**
     * Replays a buffered token stream into {@link Scanner#getNextToken0()}.
     * {@link #getNextToken()} is left intact so parser-attached disambiguation
     * still runs during diet parse.
     */
    static final class ReplayScanner extends Scanner {
        private final List<EcjToken> tokens;
        private int index;
        private int lastEmittedEnd = -1;
        private EcjToken current;

        ReplayScanner(char[] source, List<EcjToken> tokens) {
            super(
                    false /*tokenizeComments*/,
                    false /*tokenizeWhiteSpace*/,
                    false /*checkNonExternalizedStringLiterals*/,
                    ClassFileConstants.JDK25,
                    null /*taskTags*/,
                    null /*taskPriorities*/,
                    true /*taskCaseSensitive*/);
            this.tokens = tokens;
            setSource(source);
        }

        @Override
        protected TerminalToken getNextToken0() throws InvalidInputException {
            if (this.diet) {
                return skipMethodBody();
            }
            if (this.currentPosition != lastEmittedEnd) {
                resync();
            }
            if (index >= tokens.size()) {
                current = null;
                return super.getNextToken0();
            }
            return emit(tokens.get(index++));
        }

        @Override
        public char[] getCurrentTokenSource() {
            if (current != null && current.text() != null) {
                return current.text();
            }
            return super.getCurrentTokenSource();
        }

        @Override
        public char[] getCurrentIdentifierSource() {
            if (current != null && current.text() != null && current.kind() == TokenNameIdentifier) {
                return getIdentifierIgnoringIgnorable(current.text(), 0, current.text().length);
            }
            return super.getCurrentIdentifierSource();
        }

        @Override
        public char[] getCurrentTextBlock() {
            if (current != null && current.kind() == TokenNameTextBlock && current.text() != null) {
                return current.text();
            }
            return super.getCurrentTextBlock();
        }

        @Override
        public char[] getCurrentTokenSourceString() {
            if (current != null && current.kind() == TokenNameTextBlock && current.text() != null) {
                return current.text();
            }
            return super.getCurrentTokenSourceString();
        }

        private TerminalToken skipMethodBody() {
            this.diet = false;
            this.withoutUnicodePtr = 0;
            if (this.currentPosition != lastEmittedEnd) {
                resync();
            }
            int depth = 1;
            while (index < tokens.size()) {
                EcjToken token = tokens.get(index++);
                if (token.kind() == TokenNameLBRACE) {
                    depth++;
                } else if (token.kind() == TokenNameRBRACE) {
                    depth--;
                    if (depth == 0) {
                        emitPositions(token);
                        current = token;
                        lastEmittedEnd = token.end();
                        return this.currentPosition > this.eofPosition ? TokenNameEOF : TokenNameRBRACE;
                    }
                }
            }
            current = null;
            this.currentPosition = this.eofPosition + 1;
            lastEmittedEnd = this.currentPosition;
            return TokenNameEOF;
        }

        private void resync() {
            int pos = this.currentPosition;
            int lo = 0;
            int hi = tokens.size();
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (tokens.get(mid).start() < pos) {
                    lo = mid + 1;
                } else {
                    hi = mid;
                }
            }
            index = lo;
            current = null;
        }

        private TerminalToken emit(EcjToken token) throws InvalidInputException {
            current = token;
            // Identifier and import kinds depend on restricted-keyword scan
            // context. Re-scan those tokens with the live scanner so diet
            // parse sees the same promotions as a normal ECJ parse.
            if (token.kind() == TokenNameIdentifier || token.kind() == TokenNameimport) {
                this.startPosition = token.start();
                this.currentPosition = token.start();
                this.withoutUnicodePtr = 0;
                TerminalToken kind = super.getNextToken0();
                lastEmittedEnd = this.currentPosition;
                return kind;
            }
            emitPositions(token);
            lastEmittedEnd = token.end();
            return token.kind();
        }

        private void emitPositions(EcjToken token) {
            this.startPosition = token.start();
            this.currentPosition = token.end();
            char[] text = token.text();
            if (text != null && token.kind() != TokenNameTextBlock) {
                if (this.withoutUnicodeBuffer == null || this.withoutUnicodeBuffer.length <= text.length) {
                    this.withoutUnicodeBuffer = new char[text.length + 1];
                }
                System.arraycopy(text, 0, this.withoutUnicodeBuffer, 1, text.length);
                this.withoutUnicodePtr = text.length;
            } else {
                this.withoutUnicodePtr = 0;
            }
        }
    }
}
