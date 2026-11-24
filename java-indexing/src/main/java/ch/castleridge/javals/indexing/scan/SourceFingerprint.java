/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.scan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

/**
 * Size + mtime stamp used to decide whether an {@link InputSource} needs
 * (re)scanning. {@code null} from {@link #of(InputSource)} means the
 * fingerprint could not be read and the source should be treated as changed.
 */
public record SourceFingerprint(long size, long mtimeMillis) {

    /**
     * Fingerprint for jars (the jar file) and JDKs ({@code release} if
     * present, else the java home directory). Returns {@code null} for
     * unsupported kinds or I/O failures.
     */
    public static SourceFingerprint of(InputSource src) {
        if (src instanceof JarInput jar) {
            return ofPath(jar.jar());
        }
        if (src instanceof JrtInput jrt) {
            Path release = jrt.javaHome.resolve("release");
            if (Files.isRegularFile(release)) {
                return ofPath(release);
            }
            return ofPath(jrt.javaHome);
        }
        return null;
    }

    private static SourceFingerprint ofPath(Path path) {
        if (path == null) {
            return null;
        }
        try {
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
            long size = attrs.isDirectory() ? 0L : attrs.size();
            long mtime = attrs.lastModifiedTime().toMillis();
            return new SourceFingerprint(size, mtime);
        } catch (IOException e) {
            return null;
        }
    }
}
