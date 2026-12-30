/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 */
package ch.castleridge.javals.mcp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executors;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import ch.castleridge.javals.McpEndpointParams;

/**
 * Localhost Streamable-HTTP MCP server exposing position-first Java query tools.
 */
public final class McpHttpServer implements AutoCloseable {

    private static final Gson GSON = new Gson();
    private static final String PROTOCOL_VERSION = "2025-03-26";
    private static final Set<String> SUPPORTED_PROTOCOL_VERSIONS = Set.of(
            "2024-11-05", "2025-03-26", "2025-06-18", "2025-11-25");

    private final AgentQueryService queries;
    private final String token;
    private HttpServer http;
    private McpEndpointParams endpoint;

    public McpHttpServer(AgentQueryService queries) {
        this.queries = Objects.requireNonNull(queries, "queries");
        this.token = newToken();
    }

    public synchronized McpEndpointParams start() throws IOException {
        if (http != null) {
            return endpoint;
        }
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/mcp", this::handle);
        http.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "java-ls-mcp");
            t.setDaemon(true);
            return t;
        }));
        http.start();
        int port = http.getAddress().getPort();
        endpoint = new McpEndpointParams("http://127.0.0.1:" + port + "/mcp", token);
        return endpoint;
    }

    public McpEndpointParams endpoint() {
        return endpoint;
    }

    public String token() {
        return token;
    }

    @Override
    public synchronized void close() {
        if (http != null) {
            http.stop(0);
            http = null;
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            if (!originAllowed(exchange)) {
                writeJson(exchange, 403, errorBody(null, -32000, "forbidden origin"));
                return;
            }
            if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().add("Allow", "GET, POST, OPTIONS");
                exchange.sendResponseHeaders(204, -1);
                return;
            }
            if (!authorized(exchange)) {
                writeJson(exchange, 401, errorBody(null, -32001, "unauthorized"));
                return;
            }
            if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().add("Allow", "GET, POST, OPTIONS");
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().add("Allow", "GET, POST, OPTIONS");
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            String body = readBody(exchange.getRequestBody());
            JsonElement parsed = JsonParser.parseString(body.isBlank() ? "{}" : body);
            if (parsed.isJsonArray()) {
                JsonArray responses = new JsonArray();
                for (JsonElement element : parsed.getAsJsonArray()) {
                    JsonObject response = dispatch(element);
                    if (response != null) responses.add(response);
                }
                writeJson(exchange, 200, GSON.toJson(responses));
                return;
            }
            JsonObject response = dispatch(parsed);
            if (response == null) {
                exchange.sendResponseHeaders(202, -1);
                return;
            }
            writeJson(exchange, 200, GSON.toJson(response));
        } catch (RuntimeException e) {
            writeJson(exchange, 500, errorBody(null, -32603, e.getMessage()));
        } finally {
            exchange.close();
        }
    }

    private JsonObject dispatch(JsonElement element) {
        if (element == null || !element.isJsonObject()) {
            return errorObject(null, -32600, "invalid request");
        }
        JsonObject request = element.getAsJsonObject();
        JsonElement id = request.get("id");
        String method = request.has("method") && request.get("method").isJsonPrimitive()
                ? request.get("method").getAsString()
                : "";
        if (id == null || id.isJsonNull()) {
            return null;
        }
        return switch (method) {
            case "initialize" -> result(id, initializeResult(request.get("params")));
            case "ping" -> result(id, new JsonObject());
            case "tools/list" -> result(id, toolsList());
            case "tools/call" -> result(id, toolsCall(request.getAsJsonObject("params")));
            default -> errorObject(id, -32601, "method not found: " + method);
        };
    }

    private JsonObject initializeResult(JsonElement params) {
        JsonObject result = new JsonObject();
        result.addProperty("protocolVersion", negotiatedProtocolVersion(params));
        JsonObject capabilities = new JsonObject();
        capabilities.add("tools", new JsonObject());
        result.add("capabilities", capabilities);
        JsonObject serverInfo = new JsonObject();
        serverInfo.addProperty("name", "java-ls");
        serverInfo.addProperty("version", "0.1.2");
        result.add("serverInfo", serverInfo);
        return result;
    }

    private JsonObject toolsList() {
        JsonObject result = new JsonObject();
        JsonArray tools = new JsonArray();
        tools.add(tool("java_status",
                "Report whether the Java index is ready, including type counts.",
                props(),
                List.of()));
        tools.add(tool("java_search",
                "Discover Java symbols. mode=declarations finds definitions; mode=mentions finds identifier uses, including JDK types used in the workspace. Returns file:line:col handles.",
                props(
                        "query", prop("string", "Type, member, or identifier name"),
                        "mode", prop("string", "declarations (default) or mentions"),
                        "limit", prop("integer", "Max hits, default 50"),
                        "offset", prop("integer", "Start offset for pagination"),
                        "inJars", prop("boolean", "Include dependency jars in search scope"),
                        "inJdk", prop("boolean", "Include the JDK in search scope")),
                List.of("query")));
        tools.add(tool("java_outline",
                "Return a compact file outline with file:line:col selection handles.",
                props(
                        "file", prop("string", "Workspace-relative path, absolute path, or source URI"),
                        "name", prop("string", "Optional member or type name filter")),
                List.of("file")));
        tools.add(tool("java_at",
                "Bind the symbol at a file position to its kind, signature, and definition handle.",
                props(
                        "file", prop("string", "Workspace-relative path, absolute path, or source URI"),
                        "line", prop("integer", "1-based line"),
                        "column", prop("integer", "1-based column"),
                        "javadoc", prop("boolean", "Include javadoc; default false")),
                List.of("file", "line", "column")));
        tools.add(tool("java_references",
                "Find precise references to the symbol at a file position as file:line:col plus the source line.",
                props(
                        "file", prop("string", "Workspace-relative path, absolute path, or source URI"),
                        "line", prop("integer", "1-based line"),
                        "column", prop("integer", "1-based column"),
                        "limit", prop("integer", "Page size, default 50"),
                        "offset", prop("integer", "Start offset for pagination"),
                        "inJars", prop("boolean", "Also search dependency jars"),
                        "inJdk", prop("boolean", "Also search JDK sources")),
                List.of("file", "line", "column")));
        tools.add(tool("java_hierarchy",
                "Type or call hierarchy for the symbol at a file position.",
                props(
                        "file", prop("string", "Workspace-relative path, absolute path, or source URI"),
                        "line", prop("integer", "1-based line"),
                        "column", prop("integer", "1-based column"),
                        "direction", prop("string", "supertypes, subtypes, callers, or callees"),
                        "inJars", prop("boolean", "Also search dependency jars"),
                        "inJdk", prop("boolean", "Also search JDK sources")),
                List.of("file", "line", "column", "direction")));
        result.add("tools", tools);
        return result;
    }

    private JsonObject toolsCall(JsonObject params) {
        String name = params != null && params.has("name") ? params.get("name").getAsString() : "";
        JsonObject args = params != null && params.has("arguments") && params.get("arguments").isJsonObject()
                ? params.getAsJsonObject("arguments")
                : new JsonObject();
        String text;
        boolean error = false;
        try {
            text = switch (name) {
                case "java_status" -> queries.status();
                case "java_search" -> queries.search(
                        stringArg(args, "query"), stringArg(args, "mode"),
                        intArg(args, "limit"), intArg(args, "offset"),
                        boolArg(args, "inJars"), boolArg(args, "inJdk"));
                case "java_outline" -> queries.outline(
                        stringArg(args, "file"), stringArg(args, "name"));
                case "java_at" -> queries.at(
                        stringArg(args, "file"), intArg(args, "line"), intArg(args, "column"),
                        boolArg(args, "javadoc"));
                case "java_references" -> queries.references(
                        stringArg(args, "file"), intArg(args, "line"), intArg(args, "column"),
                        intArg(args, "limit"), intArg(args, "offset"),
                        boolArg(args, "inJars"), boolArg(args, "inJdk"));
                case "java_hierarchy" -> queries.hierarchy(
                        stringArg(args, "file"), intArg(args, "line"), intArg(args, "column"),
                        stringArg(args, "direction"),
                        boolArg(args, "inJars"), boolArg(args, "inJdk"));
                default -> {
                    error = true;
                    yield "unknown tool: " + name;
                }
            };
        } catch (RuntimeException e) {
            error = true;
            text = "error: " + e.getMessage();
        }
        if (text != null && text.startsWith("error:")) {
            error = true;
        }
        JsonObject result = new JsonObject();
        JsonArray content = new JsonArray();
        JsonObject item = new JsonObject();
        item.addProperty("type", "text");
        item.addProperty("text", text == null ? "" : text);
        content.add(item);
        result.add("content", content);
        result.addProperty("isError", error);
        return result;
    }

    private boolean authorized(HttpExchange exchange) {
        Headers headers = exchange.getRequestHeaders();
        String authorization = first(headers, "Authorization");
        if (authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)
                && token.equals(authorization.substring(7).trim())) {
            return true;
        }
        String headerToken = first(headers, "X-Javals-Mcp-Token");
        if (token.equals(headerToken)) {
            return true;
        }
        URI uri = exchange.getRequestURI();
        String query = uri == null ? null : uri.getQuery();
        if (query != null) {
            for (String part : query.split("&")) {
                int eq = part.indexOf('=');
                if (eq > 0 && "token".equals(part.substring(0, eq))
                        && token.equals(urlDecode(part.substring(eq + 1)))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean originAllowed(HttpExchange exchange) {
        String origin = first(exchange.getRequestHeaders(), "Origin");
        if (origin == null || origin.isBlank() || "null".equalsIgnoreCase(origin)) {
            return true;
        }
        try {
            URI uri = URI.create(origin);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost();
            if (host != null && (host.equals("127.0.0.1")
                    || host.equalsIgnoreCase("localhost")
                    || host.equals("::1"))) {
                return true;
            }
            return scheme.equals("vscode-file")
                    || scheme.equals("vscode-webview")
                    || scheme.startsWith("cursor");
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String negotiatedProtocolVersion(JsonElement params) {
        if (params != null && params.isJsonObject()) {
            JsonObject object = params.getAsJsonObject();
            if (object.has("protocolVersion") && object.get("protocolVersion").isJsonPrimitive()) {
                String requested = object.get("protocolVersion").getAsString();
                if (SUPPORTED_PROTOCOL_VERSIONS.contains(requested)) {
                    return requested;
                }
            }
        }
        return PROTOCOL_VERSION;
    }

    private static String urlDecode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            return value;
        }
    }

    private static JsonObject tool(String name, String description, Map<String, JsonObject> properties,
                                   List<String> requiredNames) {
        JsonObject tool = new JsonObject();
        tool.addProperty("name", name);
        tool.addProperty("description", description);
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();
        JsonArray required = new JsonArray();
        for (Map.Entry<String, JsonObject> entry : properties.entrySet()) {
            props.add(entry.getKey(), entry.getValue());
        }
        schema.add("properties", props);
        for (String requiredName : requiredNames) {
            required.add(requiredName);
        }
        if (!required.isEmpty()) schema.add("required", required);
        tool.add("inputSchema", schema);
        return tool;
    }

    private static Map<String, JsonObject> props(Object... keysAndValues) {
        Map<String, JsonObject> props = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keysAndValues.length; i += 2) {
            props.put((String) keysAndValues[i], (JsonObject) keysAndValues[i + 1]);
        }
        return props;
    }

    private static JsonObject prop(String type, String description) {
        JsonObject prop = new JsonObject();
        prop.addProperty("type", type);
        prop.addProperty("description", description);
        return prop;
    }

    private static JsonObject result(JsonElement id, JsonObject result) {
        JsonObject response = new JsonObject();
        response.addProperty("jsonrpc", "2.0");
        response.add("id", id);
        response.add("result", result);
        return response;
    }

    private static JsonObject errorObject(JsonElement id, int code, String message) {
        JsonObject response = new JsonObject();
        response.addProperty("jsonrpc", "2.0");
        if (id != null) response.add("id", id);
        JsonObject error = new JsonObject();
        error.addProperty("code", code);
        error.addProperty("message", message == null ? "error" : message);
        response.add("error", error);
        return response;
    }

    private static String errorBody(JsonElement id, int code, String message) {
        return GSON.toJson(errorObject(id, code, message));
    }

    private static void writeJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String readBody(InputStream in) throws IOException {
        return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }

    private static String first(Headers headers, String name) {
        List<String> values = headers.get(name);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    private static String stringArg(JsonObject args, String key) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) return null;
        return args.get(key).getAsString();
    }

    private static Integer intArg(JsonObject args, String key) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) return null;
        try {
            return args.get(key).getAsInt();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean boolArg(JsonObject args, String key) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) return false;
        try {
            return args.get(key).getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String newToken() {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}
