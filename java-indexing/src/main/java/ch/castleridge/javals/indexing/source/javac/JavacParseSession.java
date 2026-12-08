/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.source.javac;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;

import javax.tools.DiagnosticListener;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.StandardLocation;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.tools.javac.file.JavacFileManager;
import com.sun.tools.javac.parser.JavacParser;
import com.sun.tools.javac.parser.ParserFactory;
import com.sun.tools.javac.util.Context;
import com.sun.tools.javac.util.Log;

/**
 * Per-thread javac parse setup shared across files. Indexing is parse-only, so
 * one {@link Context} + {@link ParserFactory} (and a dormant empty-classpath
 * file manager for Symtab) is enough: no {@code JavacTask} and no plugins.
 */
final class JavacParseSession {

    private static final ThreadLocal<JavacParseSession> PER_THREAD =
            ThreadLocal.withInitial(JavacParseSession::new);

    private final ParserFactory parserFactory;
    private final Log log;

    private JavacParseSession() {
        Context context = new Context();
        context.put(Log.errKey, new PrintWriter(
                OutputStream.nullOutputStream(), true, StandardCharsets.UTF_8));
        context.put(DiagnosticListener.class, (DiagnosticListener<JavaFileObject>) d -> {});
        // ParserFactory → TreeMaker → Symtab needs a FileManager in the Context.
        // Keep CLASS_PATH empty; we never resolve types while indexing.
        JavacFileManager fileManager = new JavacFileManager(context, true, StandardCharsets.UTF_8);
        try {
            fileManager.setLocation(StandardLocation.CLASS_PATH, List.of());
        } catch (IOException e) {
            throw new IllegalStateException("Failed to clear javac CLASS_PATH", e);
        }
        context.put(JavaFileManager.class, fileManager);
        this.parserFactory = ParserFactory.instance(context);
        this.log = Log.instance(context);
    }

    static JavacParseSession current() {
        return PER_THREAD.get();
    }

    CompilationUnitTree parse(CharSequence content) {
        if (content == null) {
            content = "";
        }
        // Drop diagnostics from prior files so an error-heavy CU cannot abort
        // later parses via Log's error limit.
        log.clear();
        JavaFileObject prev = log.useSource(null);
        try {
            JavacParser parser = parserFactory.newParser(content, true, true, true);
            return parser.parseCompilationUnit();
        } finally {
            log.useSource(prev);
            log.flush();
        }
    }
}
