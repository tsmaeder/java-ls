/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.scan;

/**
 * Optional callback fired by {@link Scanner} after each file is indexed.
 * Implementations must be thread-safe: sources and files are processed
 * concurrently.
 */
@FunctionalInterface
public interface ScanProgressListener {

    /**
     * @param sourceUri     {@link InputSource#sourceUri()} of the file's source
     * @param sourceIndex   1-based ordinal of that source among all sources in the scan
     * @param sourceCount   total number of input sources in the scan
     * @param filesInSource number of files indexed so far in this source
     */
    void onFileIndexed(String sourceUri, int sourceIndex, int sourceCount, int filesInSource);

    /**
     * Fired once when an external source (jar / JDK) is loaded from the on-disk
     * index cache instead of being walked and re-indexed.
     *
     * @param sourceUri   {@link InputSource#sourceUri()} of the cached source
     * @param sourceIndex 1-based ordinal of that source among all sources in the scan
     * @param sourceCount total number of input sources in the scan
     */
    default void onCacheHit(String sourceUri, int sourceIndex, int sourceCount) {}

    /**
     * Fired when a source begins indexing, including cache-hit jars before the
     * {@code .jix} load finishes.
     *
     * @param sourceUri   {@link InputSource#sourceUri()} of the source
     * @param sourceIndex 1-based ordinal of that source among all sources in the scan
     * @param sourceCount total number of input sources in the scan
     */
    default void onSourceStarted(String sourceUri, int sourceIndex, int sourceCount) {}

    /**
     * Fired when a source finishes indexing, including cache hits and failed walks.
     *
     * @param sourceUri     {@link InputSource#sourceUri()} of the source
     * @param sourceIndex   1-based ordinal of that source among all sources in the scan
     * @param sourceCount   total number of input sources in the scan
     * @param filesInSource number of files indexed in this source
     */
    default void onSourceFinished(String sourceUri, int sourceIndex, int sourceCount, int filesInSource) {}
}
