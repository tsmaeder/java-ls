/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 */
package ch.castleridge.javals.indexing.source.turbine;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

import com.google.turbine.parse.Lexer;
import com.google.turbine.parse.Parser;
import com.google.turbine.tree.Tree;

/**
 * Invokes Turbine's private {@code Parser(Lexer)} entry point so a pre-lexed
 * token stream can drive diet parse.
 *
 * <p>Turbine 1.15.0 only exposes {@code Parser.parse(SourceFile)}, which always
 * builds its own {@code StreamLexer}. This bridge is the intentional escape
 * hatch until a public {@code parse(Lexer)} API exists.
 */
final class TurbineDietParser {

    private static final MethodHandle NEW_PARSER;
    private static final MethodHandle COMPILATION_UNIT;

    static {
        try {
            Constructor<Parser> ctor = Parser.class.getDeclaredConstructor(Lexer.class);
            ctor.setAccessible(true);
            Method compilationUnit = Parser.class.getDeclaredMethod("compilationUnit");
            compilationUnit.setAccessible(true);
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            NEW_PARSER = lookup.unreflectConstructor(ctor);
            COMPILATION_UNIT = lookup.unreflect(compilationUnit);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private TurbineDietParser() {}

    static Tree.CompUnit parse(Lexer lexer) {
        try {
            Object parser = NEW_PARSER.invoke(lexer);
            return (Tree.CompUnit) COMPILATION_UNIT.invoke(parser);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("Turbine diet parse via Lexer failed", t);
        }
    }
}
