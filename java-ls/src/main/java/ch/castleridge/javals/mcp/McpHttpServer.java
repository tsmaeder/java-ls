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
 * Localhost Streamable-HTTP MCP server exposing name-first Java query tools.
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
                Map.of()));
        tools.add(tool("java_search",
                "Find Java types and members by name. Prefer this over grep for symbols.",
                Map.of(
                        "query", prop("string", "Type or member name, or substring"),
                        "limit", prop("integer", "Max hits, default 50"),
                        "inJars", prop("boolean", "Include dependency jars"),
                        "inJdk", prop("boolean", "Include the JDK"))));
        tools.add(tool("java_type",
                "Return a compact declaration outline for a type from the index.",
                Map.of(
                        "name", prop("string", "Simple or qualified type name"),
                        "inJars", prop("boolean", "Include dependency jars"),
                        "inJdk", prop("boolean", "Include the JDK"))));
        tools.add(tool("java_resolve",
                "Resolve a named symbol to its declaration, signature, and javadoc.",
                Map.of(
                        "name", prop("string", "Type, field, or method; overloads use signatures"),
                        "contextFile", prop("string", "Optional source file for classpath visibility"),
                        "inJars", prop("boolean", "Include dependency jars"),
                        "inJdk", prop("boolean", "Include the JDK"))));
        tools.add(tool("java_references",
                "Find precise references to a named symbol as path:line: source line.",
                Map.of(
                        "name", prop("string", "Type, field, or method; overloads use signatures"),
                        "contextFile", prop("string", "Optional source file for classpath visibility"),
                        "limit", prop("integer", "Page size, default 50"),
                        "offset", prop("integer", "Start offset for pagination"),
                        "inJars", prop("boolean", "Include dependency jars"),
                        "inJdk", prop("boolean", "Include the JDK"))));
        tools.add(tool("java_hierarchy",
                "Type or call hierarchy for a named symbol.",
                Map.of(
                        "name", prop("string", "Type or method name"),
                        "direction", prop("string", "supertypes, subtypes, callers, or callees"),
                        "contextFile", prop("string", "Optional source file for classpath visibility"),
                        "inJars", prop("boolean", "Include dependency jars"),
                        "inJdk", prop("boolean", "Include the JDK"))));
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
                        stringArg(args, "query"), intArg(args, "limit"),
                        boolArg(args, "inJars"), boolArg(args, "inJdk"));
                case "java_type" -> queries.typeOutline(
                        stringArg(args, "name"), boolArg(args, "inJars"), boolArg(args, "inJdk"));
                case "java_resolve" -> queries.resolve(
                        stringArg(args, "name"), stringArg(args, "contextFile"),
                        boolArg(args, "inJars"), boolArg(args, "inJdk"));
                case "java_references" -> queries.references(
                        stringArg(args, "name"), stringArg(args, "contextFile"),
                        intArg(args, "limit"), intArg(args, "offset"),
                        boolArg(args, "inJars"), boolArg(args, "inJdk"));
                case "java_hierarchy" -> queries.hierarchy(
                        stringArg(args, "name"), stringArg(args, "direction"),
                        stringArg(args, "contextFile"),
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

    private static JsonObject tool(String name, String description, Map<String, JsonObject> properties) {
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
        if (properties.containsKey("query")) required.add("query");
        if (properties.containsKey("name")) required.add("name");
        if (properties.containsKey("direction")) required.add("direction");
        if (!required.isEmpty()) schema.add("required", required);
        tool.add("inputSchema", schema);
        return tool;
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
