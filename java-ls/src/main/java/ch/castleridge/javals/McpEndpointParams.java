/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 */
package ch.castleridge.javals;

/**
 * Payload of {@code javals/mcpEndpoint}: localhost MCP URL and auth token.
 */
public class McpEndpointParams {

    private String url;
    private String token;

    public McpEndpointParams() {}

    public McpEndpointParams(String url, String token) {
        this.url = url;
        this.token = token;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }
}
