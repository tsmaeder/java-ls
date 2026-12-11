/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 */
package ch.castleridge.javals.indexing.source.turbine;

import com.google.turbine.parse.Token;

/**
 * A cached Turbine lexer token. {@code value} is non-null for identifiers and
 * literals; otherwise it is {@code null}.
 */
record TurbineToken(Token kind, String value, int position) {}
