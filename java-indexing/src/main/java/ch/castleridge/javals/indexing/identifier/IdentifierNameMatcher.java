/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.identifier;

/**
 * Matches identifier simple names for workspace-symbol search: blank queries
 * match everything; otherwise case-insensitive substring, plus camel-hump when
 * the query contains an uppercase character.
 */
public final class IdentifierNameMatcher {

    private IdentifierNameMatcher() {}

    /**
     * @return {@code true} when {@code name} matches {@code query}. A null or
     *         blank {@code query} matches any non-null {@code name}.
     */
    public static boolean matches(String query, String name) {
        if (name == null) return false;
        if (query == null || query.isBlank()) return true;
        if (containsIgnoreCase(name, query)) return true;
        if (hasUpperCase(query)) return camelHumpMatch(query, name);
        return false;
    }

    private static boolean containsIgnoreCase(String name, String query) {
        int nLen = name.length();
        int qLen = query.length();
        if (qLen > nLen) return false;
        outer:
        for (int i = 0; i <= nLen - qLen; i++) {
            for (int j = 0; j < qLen; j++) {
                if (Character.toLowerCase(name.charAt(i + j)) != Character.toLowerCase(query.charAt(j))) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static boolean hasUpperCase(String query) {
        for (int i = 0; i < query.length(); i++) {
            if (Character.isUpperCase(query.charAt(i))) return true;
        }
        return false;
    }

    /**
     * Walk {@code name} left to right: lowercase letters may be skipped while
     * looking for the next query character; an uppercase letter in the name
     * that does not match the current query character fails the match.
     * Uppercase query characters must match exactly; lowercase query characters
     * match case-insensitively.
     */
    private static boolean camelHumpMatch(String query, String name) {
        int qi = 0;
        int ni = 0;
        int nLen = name.length();
        int qLen = query.length();
        while (qi < qLen && ni < nLen) {
            char qc = query.charAt(qi);
            char nc = name.charAt(ni);
            if (queryCharMatches(qc, nc)) {
                qi++;
                ni++;
            } else if (Character.isLowerCase(nc)) {
                ni++;
            } else {
                return false;
            }
        }
        return qi == qLen;
    }

    private static boolean queryCharMatches(char qc, char nc) {
        if (Character.isUpperCase(qc)) {
            return qc == nc;
        }
        return Character.toLowerCase(qc) == Character.toLowerCase(nc);
    }
}
