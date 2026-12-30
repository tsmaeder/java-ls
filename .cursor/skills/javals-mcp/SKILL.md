---
name: javals-mcp
description: Queries Java symbols through JavaLS MCP tools instead of grepping or reading whole files. Use when working in a Java workspace with JavaLS running and MCP enabled, or when looking up Java types, members, references, or hierarchies.
---

# JavaLS MCP queries

When JavaLS MCP tools are available, use them for Java symbol questions. Read a file only after a tool returns a location you still need to inspect.

## Tools

- `java_status`: check whether the index is ready before trusting empty results.
- `java_search`: discover symbols. `mode=declarations` finds definitions; `mode=mentions` finds identifier uses, including JDK types such as `Objects`.
- `java_outline`: compact file outline with `file:line:col` selection handles.
- `java_at`: bind the symbol at a file position to its kind, signature, and definition handle.
- `java_references`: precise references to the symbol at a file position as `file:line:col` plus the source line.
- `java_hierarchy`: `supertypes`, `subtypes`, `callers`, or `callees` for the symbol at a file position.

## Usage

- Prefer these tools over grep for Java types, methods, fields, references, and hierarchies.
- Address symbols with the `file:line:col` handles returned by search, outline, or `java_at`. Pass those values back as `file`, `line`, and `column`.
- Use `java_search` with `mode=mentions` to find workspace uses of library types, then `java_at` on a mention to bind the resolved symbol.
- Point at the actual use or declaration. Overloads, imports, and classpath shadowing resolve from that file position.
- If a tool returns `server_starting`, wait and retry after `java_status` reports `ready`.
- Workspace sources are searched by default. Set `inJars` or `inJdk` only when the search itself should include dependencies or the JDK.
- Use `offset` from a truncated result to read the next page.
