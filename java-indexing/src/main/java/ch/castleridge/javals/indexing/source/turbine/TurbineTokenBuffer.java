/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 */
package ch.castleridge.javals.indexing.source.turbine;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.google.turbine.diag.SourceFile;
import com.google.turbine.model.TurbineJavadoc;
import com.google.turbine.parse.Lexer;
import com.google.turbine.parse.StreamLexer;
import com.google.turbine.parse.Token;
import com.google.turbine.parse.UnicodeEscapePreprocessor;

/**
 * Lexes a source file once into an in-memory token list that can be replayed
 * for diet parse and mined for identifier names.
 */
final class TurbineTokenBuffer {

    private final List<TurbineToken> tokens;
    private final Set<String> identifiers;

    private TurbineTokenBuffer(List<TurbineToken> tokens, Set<String> identifiers) {
        this.tokens = tokens;
        this.identifiers = identifiers;
    }

    static TurbineTokenBuffer lex(String resourcePath, String source) {
        StreamLexer lexer = new StreamLexer(
                new UnicodeEscapePreprocessor(new SourceFile(resourcePath, source)));
        List<TurbineToken> tokens = new ArrayList<>();
        Set<String> identifiers = new HashSet<>();
        for (Token kind = lexer.next(); kind != Token.EOF; kind = lexer.next()) {
            String value = needsValue(kind) ? lexer.stringValue() : null;
            tokens.add(new TurbineToken(kind, value, lexer.position()));
            if (kind == Token.IDENT && value != null && !value.isEmpty()) {
                identifiers.add(value);
            }
        }
        return new TurbineTokenBuffer(tokens, identifiers);
    }

    Set<String> identifiers() {
        return identifiers;
    }

    Lexer asLexer(SourceFile source) {
        return new ReplayingLexer(source, tokens);
    }

    private static boolean needsValue(Token kind) {
        return switch (kind) {
            case IDENT,
                    CHAR_LITERAL,
                    LONG_LITERAL,
                    DOUBLE_LITERAL,
                    FLOAT_LITERAL,
                    INT_LITERAL,
                    STRING_LITERAL ->
                true;
            default -> false;
        };
    }

    private static final class ReplayingLexer implements Lexer {
        private final SourceFile source;
        private final List<TurbineToken> tokens;
        private int index;
        private TurbineToken current;

        ReplayingLexer(SourceFile source, List<TurbineToken> tokens) {
            this.source = source;
            this.tokens = tokens;
        }

        @Override
        public SourceFile source() {
            return source;
        }

        @Override
        public Token next() {
            if (index < tokens.size()) {
                current = tokens.get(index++);
                return current.kind();
            }
            current = null;
            return Token.EOF;
        }

        @Override
        public String stringValue() {
            return current == null ? null : current.value();
        }

        @Override
        public int position() {
            return current == null ? 0 : current.position();
        }

        @Override
        public TurbineJavadoc javadoc() {
            return null;
        }
    }
}
