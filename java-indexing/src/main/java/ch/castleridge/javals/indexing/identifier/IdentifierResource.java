/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.identifier;

import ch.castleridge.javals.indexing.model.ResourceUris;

/**
 * One indexed resource that participates in the identifier index,
 * addressed the same way as type entries.
 */
public record IdentifierResource(String sourceUri, String resourcePath) {
    public String resourceUri() {
        return ResourceUris.resolve(sourceUri, resourcePath);
    }
}
