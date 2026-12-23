/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 */
package ch.castleridge.javals.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ch.castleridge.javals.JavaLanguageServer;
import ch.castleridge.javals.McpEndpointParams;

class McpHttpServerTest {

    @Test
    void mcpDisabledDoesNotOpenEndpoint() throws Exception {
        JavaLanguageServer server = new JavaLanguageServer();
        server.initialize(new InitializeParams()).get();
        assertEquals(null, server.mcpEndpoint());
        server.shutdown().get();
    }

    @Test
    void mcpRequiresTokenAndServesTools(@TempDir Path tempDir) throws Exception {
        Path src = tempDir.resolve("src");
        Files.createDirectories(src.resolve("com/example"));
        Files.writeString(src.resolve("com/example/OrderService.java"), """
                package com.example;
                public class OrderService {
                    public static class Result {}
                    public String find(String id) { return id; }
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(src.resolve("com/example/Checkout.java"), """
                package com.example;
                public class Checkout {
                    String run(OrderService service) { return service.find("a"); }
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("mbt.json"), """
                {
                  "namespaces": {
                    "app": { "sources": ["src"] }
                  },
                  "dependencyModules": []
                }
                """, StandardCharsets.UTF_8);

        JavaLanguageServer server = new JavaLanguageServer();
        InitializeParams params = new InitializeParams();
        WorkspaceFolder folder = new WorkspaceFolder(tempDir.toUri().toString(), "ws");
        params.setWorkspaceFolders(java.util.List.of(folder));
        params.setInitializationOptions(Map.of(
                "workspacePath", tempDir.toString(),
                "mcp", true,
                "identifierIndex", "bloom"));
        server.initialize(params).get();

        McpEndpointParams endpoint = awaitEndpoint(server);
        assertNotNull(endpoint);
        assertTrue(endpoint.getUrl().startsWith("http://127.0.0.1:"));

        HttpClient client = HttpClient.newHttpClient();
        HttpResponse<String> unauthorized = client.send(
                HttpRequest.newBuilder(URI.create(endpoint.getUrl()))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(401, unauthorized.statusCode());

        JsonObject initialize = rpc(client, endpoint, 20, "initialize",
                "{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},\"clientInfo\":{\"name\":\"test\",\"version\":\"0\"}}");
        assertEquals("2025-03-26",
                initialize.getAsJsonObject("result").get("protocolVersion").getAsString());

        HttpResponse<String> forbidden = client.send(
                HttpRequest.newBuilder(URI.create(endpoint.getUrl()))
                        .header("Content-Type", "application/json")
                        .header("Authorization", "Bearer " + endpoint.getToken())
                        .header("Origin", "https://evil.example")
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"jsonrpc\":\"2.0\",\"id\":21,\"method\":\"ping\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(403, forbidden.statusCode());

        HttpResponse<String> get = client.send(
                HttpRequest.newBuilder(URI.create(endpoint.getUrl() + "?token=" + endpoint.getToken()))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(405, get.statusCode());

        JsonObject list = rpc(client, endpoint, 2, "tools/list", "{}");
        assertTrue(list.getAsJsonObject("result").getAsJsonArray("tools").size() >= 6);

        awaitReady(client, endpoint);

        JsonObject search = call(client, endpoint, 3, "java_search",
                "{\"query\":\"OrderService\"}");
        String searchText = toolText(search);
        assertTrue(searchText.contains("com.example.OrderService"), searchText);

        JsonObject type = call(client, endpoint, 4, "java_type",
                "{\"name\":\"com.example.OrderService\"}");
        String typeText = toolText(type);
        assertTrue(typeText.contains("find"), typeText);
        assertTrue(typeText.contains("com.example.OrderService.Result"), typeText);
        assertFalse(typeText.contains("no matches"), typeText);

        JsonObject nested = call(client, endpoint, 41, "java_type",
                "{\"name\":\"com.example.OrderService.Result\"}");
        String nestedText = toolText(nested);
        assertTrue(nestedText.contains("com.example.OrderService.Result"), nestedText);

        JsonObject pkg = call(client, endpoint, 40, "java_search",
                "{\"query\":\"com.example\"}");
        String pkgText = toolText(pkg);
        assertTrue(pkgText.contains("com.example.OrderService"), pkgText);
        assertTrue(pkgText.contains("com.example.Checkout"), pkgText);

        JsonObject resolve = call(client, endpoint, 5, "java_resolve",
                "{\"name\":\"com.example.OrderService.find(String)\"}");
        String resolveText = toolText(resolve);
        assertTrue(resolveText.contains("OrderService"), resolveText);

        JsonObject refs = call(client, endpoint, 6, "java_references",
                "{\"name\":\"com.example.OrderService.find(String)\"}");
        String refsText = toolText(refs);
        assertTrue(refsText.contains("Checkout.java"), refsText);

        server.shutdown().get();
    }

    private static McpEndpointParams awaitEndpoint(JavaLanguageServer server) throws InterruptedException {
        for (int i = 0; i < 50; i++) {
            McpEndpointParams endpoint = server.mcpEndpoint();
            if (endpoint != null) return endpoint;
            Thread.sleep(50);
        }
        return server.mcpEndpoint();
    }

    private static void awaitReady(HttpClient client, McpEndpointParams endpoint) throws Exception {
        for (int i = 0; i < 80; i++) {
            JsonObject status = call(client, endpoint, 100 + i, "java_status", "{}");
            String text = toolText(status);
            if (text.contains("state: ready")) return;
            Thread.sleep(100);
        }
    }

    private static JsonObject call(HttpClient client, McpEndpointParams endpoint,
                                   int id, String tool, String arguments) throws Exception {
        String params = "{\"name\":\"" + tool + "\",\"arguments\":" + arguments + "}";
        return rpc(client, endpoint, id, "tools/call", params);
    }

    private static JsonObject rpc(HttpClient client, McpEndpointParams endpoint,
                                  int id, String method, String params) throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"" + method
                + "\",\"params\":" + params + "}";
        HttpResponse<String> response = client.send(
                HttpRequest.newBuilder(URI.create(endpoint.getUrl()))
                        .timeout(Duration.ofSeconds(30))
                        .header("Content-Type", "application/json")
                        .header("Authorization", "Bearer " + endpoint.getToken())
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private static String toolText(JsonObject response) {
        return response.getAsJsonObject("result")
                .getAsJsonArray("content")
                .get(0).getAsJsonObject()
                .get("text").getAsString();
    }
}
