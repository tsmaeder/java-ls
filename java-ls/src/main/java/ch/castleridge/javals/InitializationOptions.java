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
package ch.castleridge.javals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.UnaryOperator;

import org.eclipse.lsp4j.InitializeParams;

import ch.castleridge.javals.indexing.identifier.IdentifierIndexKind;
import ch.castleridge.javals.indexing.shard.DelegationPolicy;
import ch.castleridge.javals.indexing.shard.IndexServerDescriptor;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/**
 * Reads java-ls settings from an options root object (initialize
 * {@code initializationOptions} or {@code didChangeConfiguration} settings).
 */
final class InitializationOptions {

    private static final Gson GSON = new Gson();

    record Backend(String sourceIndexer, String classIndexer, String compiler) {
        static final Backend DEFAULT = new Backend("javac", "asm", "javac");
    }

    /**
     * Typed model of the {@code references} JSON object ({@code inJars} / {@code inJdk}).
     */
    record References(boolean inJars, boolean inJdk) {
        static final References DEFAULT = new References(
                ReferenceSearchScope.DEFAULT.inJars(),
                ReferenceSearchScope.DEFAULT.inJdk());

        ReferenceSearchScope scope() {
            return new ReferenceSearchScope(inJars, inJdk);
        }
    }

    private InitializationOptions() {}

    static OptionalInt referencesCandidateCap(InitializeParams params) {
        return referencesCandidateCap(optionsObject(params));
    }

    /**
     * {@code referencesCandidateCap} from an options root. Empty when the key is absent
     * or not a valid integer.
     */
    static OptionalInt referencesCandidateCap(Object optionsRoot) {
        if (!hasProperty(optionsRoot, "referencesCandidateCap")) {
            return OptionalInt.empty();
        }
        return readCap(getProperty(optionsRoot, "referencesCandidateCap"));
    }

    static OptionalInt workspaceSymbolCap(InitializeParams params) {
        return workspaceSymbolCap(optionsObject(params));
    }

    /**
     * {@code workspaceSymbolCap} from an options root. Empty when the key is absent
     * or not a valid integer. {@code <= 0} means uncapped when applied.
     */
    static OptionalInt workspaceSymbolCap(Object optionsRoot) {
        if (!hasProperty(optionsRoot, "workspaceSymbolCap")) {
            return OptionalInt.empty();
        }
        return readCap(getProperty(optionsRoot, "workspaceSymbolCap"));
    }

    /**
     * Find-references scope from initialize params. Absent {@code references} key yields
     * {@link References#DEFAULT}.
     */
    static References references(InitializeParams params) {
        return referencesFromOptions(optionsObject(params)).orElse(References.DEFAULT);
    }

    /**
     * Looks up {@code references} on an options root. Empty when the key is absent
     * (so a config update can leave the live scope unchanged).
     */
    static Optional<References> referencesFromOptions(Object optionsRoot) {
        if (!hasProperty(optionsRoot, "references")) {
            return Optional.empty();
        }
        return Optional.of(parseReferences(getProperty(optionsRoot, "references")));
    }

    /**
     * Parses a {@code references} subtree. Missing {@code inJars}/{@code inJdk} keep
     * {@link References#DEFAULT} values. A null node is treated as defaults.
     */
    static References parseReferences(Object referencesNode) {
        if (referencesNode == null
                || (referencesNode instanceof JsonElement el && el.isJsonNull())) {
            return References.DEFAULT;
        }
        boolean inJars = References.DEFAULT.inJars();
        boolean inJdk = References.DEFAULT.inJdk();
        if (referencesNode instanceof Map<?, ?> map) {
            inJars = readBoolean(map.get("inJars"), inJars);
            inJdk = readBoolean(map.get("inJdk"), inJdk);
        } else if (referencesNode instanceof JsonObject json) {
            inJars = readBoolean(json.get("inJars"), inJars);
            inJdk = readBoolean(json.get("inJdk"), inJdk);
        }
        return new References(inJars, inJdk);
    }

    /**
     * Options root for {@code workspace/didChangeConfiguration}: use nested
     * {@code javals} when present (VS Code section), otherwise the settings object itself.
     */
    static Object optionsRootFromDidChangeSettings(Object settings) {
        if (settings == null) {
            return null;
        }
        if (hasProperty(settings, "javals")) {
            Object nested = getProperty(settings, "javals");
            if (nested != null && !(nested instanceof JsonElement el && el.isJsonNull())) {
                return nested;
            }
        }
        return settings;
    }

    static Optional<String> workspacePath(InitializeParams params) {
        Object options = params == null ? null : params.getInitializationOptions();
        if (options instanceof Map<?, ?> map) {
            Object v = map.get("workspacePath");
            return v instanceof String s && !s.isBlank() ? Optional.of(s) : Optional.empty();
        }
        if (options instanceof JsonObject json) {
            JsonElement el = json.get("workspacePath");
            if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                String s = el.getAsString();
                return s == null || s.isBlank() ? Optional.empty() : Optional.of(s);
            }
        }
        return Optional.empty();
    }

    /**
     * Per-build-system importer scripts from {@code importers} on the options root.
     * Keys are arbitrary build-system ids; values are jar paths or shell command lines.
     * Absent or non-object {@code importers} yields an empty map (callers apply defaults).
     */
    static Map<String, String> importerScripts(InitializeParams params) {
        return importerScripts(optionsObject(params));
    }

    static Map<String, String> importerScripts(Object optionsRoot) {
        if (!hasProperty(optionsRoot, "importers")) {
            return Map.of();
        }
        Object importers = getProperty(optionsRoot, "importers");
        Map<String, String> out = new LinkedHashMap<>();
        if (importers instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!(e.getKey() instanceof String key) || key.isBlank()) {
                    continue;
                }
                String value = readString(e.getValue());
                if (value != null && !value.isBlank()) {
                    out.put(key, value);
                }
            }
        } else if (importers instanceof JsonObject json) {
            for (Map.Entry<String, JsonElement> e : json.entrySet()) {
                String value = readString(e.getValue());
                if (value != null && !value.isBlank()) {
                    out.put(e.getKey(), value);
                }
            }
        }
        return out;
    }

    /**
     * JSON array text for {@code maven.generatedSourceRules}. Empty when the key is absent
     * or the array is empty (callers then skip the importer flag).
     */
    static Optional<String> mavenGeneratedSourceRulesJson(InitializeParams params) {
        return mavenGeneratedSourceRulesJson(optionsObject(params));
    }

    static Optional<String> mavenGeneratedSourceRulesJson(Object optionsRoot) {
        if (!hasProperty(optionsRoot, "maven")) {
            return Optional.empty();
        }
        Object maven = getProperty(optionsRoot, "maven");
        if (maven == null || (maven instanceof JsonElement el && el.isJsonNull())) {
            return Optional.empty();
        }
        Object rules;
        if (maven instanceof Map<?, ?> map) {
            rules = map.get("generatedSourceRules");
        } else if (maven instanceof JsonObject json) {
            rules = json.has("generatedSourceRules") ? json.get("generatedSourceRules") : null;
        } else {
            return Optional.empty();
        }
        if (rules == null || (rules instanceof JsonElement el && el.isJsonNull())) {
            return Optional.empty();
        }
        if (rules instanceof List<?> list) {
            if (list.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(GSON.toJson(list));
        }
        if (rules instanceof JsonArray array) {
            if (array.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(GSON.toJson(array));
        }
        if (rules instanceof JsonElement el && el.isJsonArray()) {
            JsonArray array = el.getAsJsonArray();
            if (array.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(GSON.toJson(array));
        }
        return Optional.empty();
    }

    static Backend backend(InitializeParams params) {
        Object options = params == null ? null : params.getInitializationOptions();
        Object backend = null;
        if (options instanceof Map<?, ?> map) {
            backend = map.get("backend");
        } else if (options instanceof JsonObject json) {
            backend = json.get("backend");
        }
        if (backend == null) {
            return Backend.DEFAULT;
        }
        String sourceIndexer = Backend.DEFAULT.sourceIndexer();
        String classIndexer = Backend.DEFAULT.classIndexer();
        String compiler = Backend.DEFAULT.compiler();
        if (backend instanceof Map<?, ?> map) {
            sourceIndexer = readBackendName(map.get("sourceIndexer"), sourceIndexer, InitializationOptions::normalizeSourceIndexer);
            classIndexer = readBackendName(map.get("classIndexer"), classIndexer, InitializationOptions::normalizeClassIndexer);
            compiler = readBackendName(map.get("compiler"), compiler, InitializationOptions::normalizeCompilerBackend);
        } else if (backend instanceof JsonObject json) {
            sourceIndexer = readBackendName(json.get("sourceIndexer"), sourceIndexer, InitializationOptions::normalizeSourceIndexer);
            classIndexer = readBackendName(json.get("classIndexer"), classIndexer, InitializationOptions::normalizeClassIndexer);
            compiler = readBackendName(json.get("compiler"), compiler, InitializationOptions::normalizeCompilerBackend);
        }
        return new Backend(sourceIndexer, classIndexer, compiler);
    }

    /**
     * Remote index servers from {@code indexServers}: array of
     * {@code { id, endpoint, roles? }}. Empty when absent.
     */
    static List<IndexServerDescriptor> indexServers(InitializeParams params) {
        return indexServers(optionsObject(params));
    }

    static List<IndexServerDescriptor> indexServers(Object optionsRoot) {
        if (!hasProperty(optionsRoot, "indexServers")) {
            return List.of();
        }
        Object raw = getProperty(optionsRoot, "indexServers");
        List<IndexServerDescriptor> out = new java.util.ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                IndexServerDescriptor d = parseIndexServer(item);
                if (d != null) {
                    out.add(d);
                }
            }
        } else if (raw instanceof JsonArray array) {
            for (JsonElement el : array) {
                IndexServerDescriptor d = parseIndexServer(el);
                if (d != null) {
                    out.add(d);
                }
            }
        }
        return List.copyOf(out);
    }

    /**
     * {@code delegationPolicy} name ({@code local}, {@code maven-jdk}). Defaults to
     * {@link DelegationPolicy#LOCAL_ONLY}.
     */
    static DelegationPolicy delegationPolicy(InitializeParams params) {
        return delegationPolicy(optionsObject(params));
    }

    static DelegationPolicy delegationPolicy(Object optionsRoot) {
        if (!hasProperty(optionsRoot, "delegationPolicy")) {
            return DelegationPolicy.LOCAL_ONLY;
        }
        return DelegationPolicy.named(readString(getProperty(optionsRoot, "delegationPolicy")));
    }

    private static IndexServerDescriptor parseIndexServer(Object item) {
        if (item instanceof Map<?, ?> map) {
            String id = readString(map.get("id"));
            String endpoint = readString(map.get("endpoint"));
            List<String> roles = readStringList(map.get("roles"));
            if (id == null || id.isBlank() || endpoint == null || endpoint.isBlank()) {
                return null;
            }
            return new IndexServerDescriptor(id, endpoint, roles);
        }
        if (item instanceof JsonObject json) {
            String id = readString(json.get("id"));
            String endpoint = readString(json.get("endpoint"));
            List<String> roles = readStringList(json.get("roles"));
            if (id == null || id.isBlank() || endpoint == null || endpoint.isBlank()) {
                return null;
            }
            return new IndexServerDescriptor(id, endpoint, roles);
        }
        return null;
    }

    /**
     * Identifier store used for candidate lookup ({@code bloom} or {@code inverted}).
     * Absent / blank / unknown values yield {@link IdentifierIndexKind#BLOOM}.
     */
    static IdentifierIndexKind identifierIndex(InitializeParams params) {
        return identifierIndex(optionsObject(params));
    }

    static IdentifierIndexKind identifierIndex(Object optionsRoot) {
        if (!hasProperty(optionsRoot, "identifierIndex")) {
            return IdentifierIndexKind.BLOOM;
        }
        String raw = readString(getProperty(optionsRoot, "identifierIndex"));
        return normalizeIdentifierIndex(raw);
    }

    private static IdentifierIndexKind normalizeIdentifierIndex(String raw) {
        if (raw == null || raw.isBlank()) {
            return IdentifierIndexKind.BLOOM;
        }
        String n = raw.trim().toLowerCase(Locale.ROOT);
        return switch (n) {
            case "bloom" -> IdentifierIndexKind.BLOOM;
            case "inverted" -> IdentifierIndexKind.INVERTED;
            default -> IdentifierIndexKind.BLOOM;
        };
    }

    private static Object optionsObject(InitializeParams params) {
        return params == null ? null : params.getInitializationOptions();
    }

    private static boolean hasProperty(Object options, String key) {
        if (options instanceof Map<?, ?> map) {
            return map.containsKey(key);
        }
        if (options instanceof JsonObject json) {
            return json.has(key);
        }
        return false;
    }

    private static Object getProperty(Object options, String key) {
        if (options instanceof Map<?, ?> map) {
            return map.get(key);
        }
        if (options instanceof JsonObject json) {
            return json.get(key);
        }
        return null;
    }

    private static String readString(Object value) {
        if (value == null) return null;
        if (value instanceof String s) return s;
        if (value instanceof JsonElement el) {
            if (!el.isJsonPrimitive()) return null;
            JsonPrimitive p = el.getAsJsonPrimitive();
            if (p.isString()) return p.getAsString();
        }
        return null;
    }

    private static List<String> readStringList(Object value) {
        if (value == null) {
            return List.of();
        }
        if (value instanceof List<?> list) {
            java.util.ArrayList<String> out = new java.util.ArrayList<>();
            for (Object el : list) {
                String s = readString(el);
                if (s != null && !s.isBlank()) {
                    out.add(s);
                }
            }
            return List.copyOf(out);
        }
        if (value instanceof JsonArray array) {
            java.util.ArrayList<String> out = new java.util.ArrayList<>();
            for (JsonElement el : array) {
                String s = readString(el);
                if (s != null && !s.isBlank()) {
                    out.add(s);
                }
            }
            return List.copyOf(out);
        }
        if (value instanceof JsonElement el && el.isJsonArray()) {
            return readStringList(el.getAsJsonArray());
        }
        return List.of();
    }

    private static String readBackendName(Object value, String defaultValue, UnaryOperator<String> normalize) {
        if (value == null) return defaultValue;
        if (value instanceof String s) {
            return normalize.apply(s.isBlank() ? defaultValue : s);
        }
        if (value instanceof JsonElement el) {
            if (!el.isJsonPrimitive()) return defaultValue;
            JsonPrimitive p = el.getAsJsonPrimitive();
            if (p.isString()) {
                String s = p.getAsString();
                return normalize.apply(s == null || s.isBlank() ? defaultValue : s);
            }
        }
        return defaultValue;
    }

    private static String normalizeCompilerBackend(String raw) {
        String n = raw.trim().toLowerCase(Locale.ROOT);
        return switch (n) {
            case "javac", "ecj" -> n;
            default -> Backend.DEFAULT.sourceIndexer();
        };
    }

    private static String normalizeSourceIndexer(String raw) {
        String n = raw.trim().toLowerCase(Locale.ROOT);
        return switch (n) {
            case "javac", "ecj", "turbine" -> n;
            default -> Backend.DEFAULT.sourceIndexer();
        };
    }

    private static String normalizeClassIndexer(String raw) {
        String n = raw.trim().toLowerCase(Locale.ROOT);
        return switch (n) {
            case "asm", "turbine" -> n;
            default -> Backend.DEFAULT.classIndexer();
        };
    }

    private static boolean readBoolean(Object value, boolean defaultValue) {
        if (value == null) return defaultValue;
        if (value instanceof Boolean b) return b;
        if (value instanceof String s) {
            if ("true".equalsIgnoreCase(s.trim())) return true;
            if ("false".equalsIgnoreCase(s.trim())) return false;
            return defaultValue;
        }
        if (value instanceof JsonElement el) {
            if (el.isJsonNull() || !el.isJsonPrimitive()) return defaultValue;
            JsonPrimitive primitive = el.getAsJsonPrimitive();
            if (primitive.isBoolean()) return primitive.getAsBoolean();
            if (primitive.isString()) return readBoolean(primitive.getAsString(), defaultValue);
        }
        return defaultValue;
    }

    private static OptionalInt readCap(Object value) {
        if (value == null) return OptionalInt.empty();
        if (value instanceof Number n) {
            return OptionalInt.of(n.intValue());
        }
        if (value instanceof String s) {
            try {
                return OptionalInt.of(Integer.parseInt(s.trim()));
            } catch (NumberFormatException e) {
                return OptionalInt.empty();
            }
        }
        if (value instanceof JsonElement el) {
            if (!el.isJsonPrimitive()) return OptionalInt.empty();
            JsonPrimitive primitive = el.getAsJsonPrimitive();
            if (primitive.isNumber()) {
                return OptionalInt.of(primitive.getAsInt());
            }
            if (primitive.isString()) {
                return readCap(primitive.getAsString());
            }
        }
        return OptionalInt.empty();
    }
}
