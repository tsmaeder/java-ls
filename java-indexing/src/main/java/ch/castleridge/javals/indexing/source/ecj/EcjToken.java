/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 */
package ch.castleridge.javals.indexing.source.ecj;

import org.eclipse.jdt.internal.compiler.parser.TerminalToken;

/**
 * A cached ECJ scanner token. {@code text} is non-null when the token's
 * source cannot be recovered from {@code source[start..end)} alone
 * (unicode escapes or text blocks).
 */
record EcjToken(TerminalToken kind, int start, int end, char[] text) {}
