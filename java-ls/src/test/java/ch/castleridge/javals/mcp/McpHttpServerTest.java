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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ch.castleridge.javals.JavaLanguageServer;
import ch.castleridge.javals.McpEndpointParams;

class McpHttpServerTest {

    private static final Pattern HANDLE = Pattern.compile("^(.*):(\\d+):(\\d+)(?::.*)?$");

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

        try (RunningServer running = start(tempDir)) {
            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> unauthorized = client.send(
                    HttpRequest.newBuilder(URI.create(running.endpoint.getUrl()))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(401, unauthorized.statusCode());

            JsonObject initialize = rpc(client, running.endpoint, 20, "initialize",
                    "{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},\"clientInfo\":{\"name\":\"test\",\"version\":\"0\"}}");
            assertEquals("2025-03-26",
                    initialize.getAsJsonObject("result").get("protocolVersion").getAsString());

            HttpResponse<String> forbidden = client.send(
                    HttpRequest.newBuilder(URI.create(running.endpoint.getUrl()))
                            .header("Content-Type", "application/json")
                            .header("Authorization", "Bearer " + running.endpoint.getToken())
                            .header("Origin", "https://evil.example")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"jsonrpc\":\"2.0\",\"id\":21,\"method\":\"ping\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(403, forbidden.statusCode());

            HttpResponse<String> get = client.send(
                    HttpRequest.newBuilder(URI.create(running.endpoint.getUrl() + "?token=" + running.endpoint.getToken()))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(405, get.statusCode());

            JsonObject list = rpc(client, running.endpoint, 2, "tools/list", "{}");
            JsonArray tools = list.getAsJsonObject("result").getAsJsonArray("tools");
            assertEquals(6, tools.size());
            assertTrue(toolNames(tools).containsAll(List.of(
                    "java_status", "java_search", "java_outline", "java_at", "java_references", "java_hierarchy")));
            assertFalse(toolNames(tools).contains("java_type"));
            assertFalse(toolNames(tools).contains("java_resolve"));

            awaitReady(client, running.endpoint);

            JsonObject search = call(client, running.endpoint, 3, "java_search",
                    "{\"query\":\"OrderService\"}");
            String searchText = toolText(search);
            assertTrue(searchText.contains("OrderService"), searchText);
            assertTrue(searchText.contains("OrderService.java:"), searchText);

            JsonObject outline = call(client, running.endpoint, 4, "java_outline",
                    "{\"file\":\"src/com/example/OrderService.java\"}");
            String outlineText = toolText(outline);
            assertTrue(outlineText.contains("find"), outlineText);
            assertTrue(outlineText.contains("Result"), outlineText);
            assertFalse(outlineText.contains("no matches"), outlineText);

            Handle find = handleOnLine(outlineText, "find");
            JsonObject at = call(client, running.endpoint, 5, "java_at", find.json());
            String atText = toolText(at);
            assertTrue(atText.contains("name: find"), atText);
            assertTrue(atText.contains("kind: method"), atText);
            assertTrue(atText.contains("definition: "), atText);

            JsonObject refs = call(client, running.endpoint, 6, "java_references", find.json());
            String refsText = toolText(refs);
            assertTrue(refsText.contains("Checkout.java"), refsText);
            assertTrue(refsText.contains("Checkout.java:"), refsText);
        }
    }

    @Test
    void mentionSearchBindsJdkUseWithoutInJdk(@TempDir Path tempDir) throws Exception {
        Path srcZip = Path.of(System.getProperty("java.home")).resolve("lib/src.zip");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isRegularFile(srcZip), "JDK src.zip not present");

        Path src = tempDir.resolve("src");
        Files.createDirectories(src.resolve("com/example"));
        Files.writeString(src.resolve("com/example/Checkout.java"), """
                package com.example;
                import java.util.Objects;
                public class Checkout {
                    String run(String id) { return Objects.requireNonNull(id); }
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

        try (RunningServer running = start(tempDir)) {
            HttpClient client = HttpClient.newHttpClient();
            awaitReady(client, running.endpoint, 300);

            JsonObject declarations = call(client, running.endpoint, 10, "java_search",
                    "{\"query\":\"Objects\"}");
            String declarationText = toolText(declarations);
            assertFalse(declarationText.contains("Objects.java"), declarationText);

            JsonObject mentions = call(client, running.endpoint, 11, "java_search",
                    "{\"query\":\"Objects\",\"mode\":\"mentions\"}");
            String mentionText = toolText(mentions);
            assertTrue(mentionText.contains("Checkout.java"), mentionText);

            Handle use = sourceHandle(tempDir, "src/com/example/Checkout.java", "Objects.requireNonNull");
            JsonObject at = call(client, running.endpoint, 12, "java_at", use.json());
            String atText = toolText(at);
            assertTrue(atText.contains("name: Objects"), atText);
            assertTrue(atText.contains("Objects.java"), atText);
            assertFalse(atText.contains("no matches"), atText);

            JsonObject refs = call(client, running.endpoint, 13, "java_references", use.json());
            String refsText = toolText(refs);
            assertTrue(refsText.contains("Checkout.java"), refsText);
        }
    }

    @Test
    void sameFqnResolvesPerFileClasspath(@TempDir Path tempDir) throws Exception {
        writeModule(tempDir, "a", "alpha");
        writeModule(tempDir, "b", "beta");
        Files.writeString(tempDir.resolve("mbt.json"), """
                {
                  "namespaces": {
                    "a": { "sources": ["a/src"] },
                    "b": { "sources": ["b/src"] }
                  },
                  "dependencyModules": []
                }
                """, StandardCharsets.UTF_8);

        try (RunningServer running = start(tempDir)) {
            HttpClient client = HttpClient.newHttpClient();
            awaitReady(client, running.endpoint);

            Handle useA = sourceHandle(tempDir, "a/src/com/example/Use.java", "Foo");
            Handle useB = sourceHandle(tempDir, "b/src/com/example/Use.java", "Foo");

            String atA = toolText(call(client, running.endpoint, 20, "java_at", useA.json()));
            String atB = toolText(call(client, running.endpoint, 21, "java_at", useB.json()));
            assertTrue(atA.contains("a/src/com/example/Foo.java"), atA);
            assertFalse(atA.contains("b/src/com/example/Foo.java"), atA);
            assertTrue(atB.contains("b/src/com/example/Foo.java"), atB);
            assertFalse(atB.contains("a/src/com/example/Foo.java"), atB);
            assertTrue(atA.contains("alpha") || atA.contains("name: Foo"), atA);
        }
    }

    private static void writeModule(Path tempDir, String module, String marker) throws Exception {
        Path src = tempDir.resolve(module).resolve("src/com/example");
        Files.createDirectories(src);
        Files.writeString(src.resolve("Foo.java"), """
                package com.example;
                public class Foo {
                    public String id() { return "%s"; }
                }
                """.formatted(marker), StandardCharsets.UTF_8);
        Files.writeString(src.resolve("Use.java"), """
                package com.example;
                public class Use {
                    String run(Foo foo) { return foo.id(); }
                }
                """, StandardCharsets.UTF_8);
    }

    private static RunningServer start(Path tempDir) throws Exception {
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
        return new RunningServer(server, endpoint);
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
        awaitReady(client, endpoint, 80);
    }

    private static void awaitReady(HttpClient client, McpEndpointParams endpoint, int attempts) throws Exception {
        for (int i = 0; i < attempts; i++) {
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
                        .timeout(Duration.ofSeconds(60))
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

    private static List<String> toolNames(JsonArray tools) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < tools.size(); i++) {
            names.add(tools.get(i).getAsJsonObject().get("name").getAsString());
        }
        return names;
    }

    private static Handle handleOnLine(String text, String needle) {
        for (String line : text.split("\n")) {
            if (!line.contains(needle)) continue;
            Handle handle = parseHandle(line.trim());
            if (handle != null) return handle;
        }
        throw new AssertionError("no handle containing " + needle + " in:\n" + text);
    }

    private static Handle parseHandle(String line) {
        String candidate = line;
        int space = candidate.lastIndexOf(' ');
        if (space >= 0) candidate = candidate.substring(space + 1);
        Matcher matcher = HANDLE.matcher(candidate);
        if (!matcher.matches()) {
            matcher = HANDLE.matcher(line);
            if (!matcher.matches()) return null;
        }
        return new Handle(matcher.group(1), Integer.parseInt(matcher.group(2)), Integer.parseInt(matcher.group(3)));
    }

    private static Handle sourceHandle(Path workspace, String relative, String identifier) throws Exception {
        Path file = workspace.resolve(relative);
        String text = Files.readString(file);
        int index = text.indexOf(identifier);
        assertTrue(index >= 0, "missing " + identifier + " in " + file);
        int line = 1;
        int column = 1;
        for (int i = 0; i < index; i++) {
            if (text.charAt(i) == '\n') {
                line++;
                column = 1;
            } else {
                column++;
            }
        }
        return new Handle(relative.replace('\\', '/'), line, column);
    }

    private record Handle(String file, int line, int column) {
        String json() {
            return "{\"file\":\"" + file.replace("\\", "/") + "\",\"line\":" + line + ",\"column\":" + column + "}";
        }
    }

    private record RunningServer(JavaLanguageServer server, McpEndpointParams endpoint) implements AutoCloseable {
        @Override
        public void close() throws Exception {
            server.shutdown().get();
        }
    }
}
