/**
 * Copyright 2026 by Anysphere Inc.
 * 
 * Licensed under the MIT License.
 * 
 * SPDX-License-Identifier: MIT
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.scan;

import java.io.IOException;

/**
 * Callback shape used by {@link InputSource#walk(ResourceSink)}. The
 * walker supplies a path relative to the input source plus a
 * {@link BytesProvider} that lazily produces the content (possibly after
 * {@code walk} returns; close the walk lease only once all providers have
 * finished). Walkers must call {@link #accept} exactly once per resource;
 * if they throw, the scan bails out.
 *
 * <p>The full resource URI is not built during the walk; the scanner pairs
 * {@code relativePath} with {@link InputSource#sourceUri()} and resolves a
 * URI only when a consumer needs one (via
 * {@link ch.castleridge.javals.indexing.model.ResourceUris#resolve}).
 */
@FunctionalInterface
public interface ResourceSink {
    void accept(String relativePath, String fileName, BytesProvider bytes) throws IOException;

    @FunctionalInterface
    interface BytesProvider {
        byte[] get() throws IOException;
    }
}
