/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.cache;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * Resolves {@code ~/.javals/index-cache} and maps {@link CacheKey}s to
 * filesystem-safe relative paths under that root.
 */
public final class IndexCachePaths {

    /** Prefer percent-encoded leaf names under this length; otherwise hash. */
    static final int MAX_ENCODED_SEGMENT_CHARS = 180;
    static final int MAX_ENCODED_FILENAME_CHARS = 200;

    private static final String EXTENSION = ".jix";

    private final Path root;

    public IndexCachePaths(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    public static IndexCachePaths userDefault() {
        String home = System.getProperty("user.home");
        if (home == null || home.isBlank()) {
            home = ".";
        }
        return new IndexCachePaths(Path.of(home, ".javals", "index-cache"));
    }

    public Path root() {
        return root;
    }

    /** Absolute path of the cache file for {@code key}. */
    public Path resolve(CacheKey key) {
        return root.resolve(relativePath(key));
    }

    /**
     * Relative path under the cache root (uses {@code /} separators in the
     * logical form; returned as a {@link Path} for the local filesystem).
     */
    public Path relativePath(CacheKey key) {
        return switch (key.kind()) {
            case DEP -> depRelative(key.id());
            case JDK -> jdkRelative(key.id());
        };
    }

    private static Path depRelative(String id) {
        List<String> gav = splitGav(id);
        if (gav != null) {
            List<String> segments = new ArrayList<>();
            segments.add("deps");
            String group = gav.get(0);
            for (String part : group.split("\\.", -1)) {
                segments.add(encodeSegment(part));
            }
            for (int i = 1; i < gav.size(); i++) {
                segments.add(encodeSegment(gav.get(i)));
            }
            String last = segments.remove(segments.size() - 1) + EXTENSION;
            if (last.length() > MAX_ENCODED_FILENAME_CHARS) {
                return Path.of("deps", "_hash", sha256Hex(id) + EXTENSION);
            }
            segments.add(last);
            return Path.of(segments.get(0), segments.subList(1, segments.size()).toArray(String[]::new));
        }
        return otherRelative(id);
    }

    private static Path jdkRelative(String id) {
        String encoded = percentEncode(id);
        if (encoded.length() <= MAX_ENCODED_FILENAME_CHARS) {
            return Path.of("jdk", encoded + EXTENSION);
        }
        return Path.of("jdk", "_hash", sha256Hex(id) + EXTENSION);
    }

    private static Path otherRelative(String id) {
        String encoded = percentEncode(id);
        if (encoded.length() <= MAX_ENCODED_FILENAME_CHARS) {
            return Path.of("other", encoded + EXTENSION);
        }
        return Path.of("other", "_hash", sha256Hex(id) + EXTENSION);
    }

    /**
     * GAV-like {@code group:artifact:version} with optional further
     * {@code :classifier} segments. Returns null when the id should use
     * the {@code other/} layout.
     */
    static List<String> splitGav(String id) {
        if (id == null || id.isBlank()) return null;
        String[] parts = id.split(":", -1);
        if (parts.length < 3) return null;
        for (String part : parts) {
            if (part.isEmpty()) return null;
        }
        // Reject Windows drive-ish or path-like first segments that are not groups.
        if (parts[0].length() == 1) return null;
        List<String> out = new ArrayList<>(parts.length);
        for (String part : parts) {
            out.add(part);
        }
        return out;
    }

    static String encodeSegment(String raw) {
        String encoded = percentEncode(raw);
        if (encoded.length() > MAX_ENCODED_SEGMENT_CHARS) {
            return "_h_" + sha256Hex(raw);
        }
        return encoded;
    }

    /**
     * Percent-encode every byte that is not unreserved for path segments
     * ({@code A-Z a-z 0-9 - _ .}). Uppercase hex, UTF-8.
     */
    static String percentEncode(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        byte[] bytes = raw.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            int c = b & 0xFF;
            if (isUnreserved(c)) {
                sb.append((char) c);
            } else {
                sb.append('%');
                sb.append(String.format(Locale.ROOT, "%02X", c));
            }
        }
        return sb.toString();
    }

    private static boolean isUnreserved(int c) {
        return (c >= 'A' && c <= 'Z')
                || (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == '-' || c == '_' || c == '.';
    }

    static String sha256Hex(String raw) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
