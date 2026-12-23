/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 */
package ch.castleridge.javals;

import org.eclipse.lsp4j.jsonrpc.services.JsonNotification;
import org.eclipse.lsp4j.services.LanguageClient;

/**
 * Language client with java-ls notifications used by the editor MCP endpoint.
 */
public interface JavaLanguageClient extends LanguageClient {

    @JsonNotification("javals/mcpEndpoint")
    void mcpEndpoint(McpEndpointParams params);
}
