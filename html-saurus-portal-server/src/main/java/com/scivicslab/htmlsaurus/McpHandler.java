package com.scivicslab.htmlsaurus;

import com.scivicslab.pojoactor.core.ActorRef;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * MCP (Model Context Protocol) handler for html-saurus.
 *
 * <p>Exposes document operations as MCP tools over JSON-RPC 2.0 at the {@code /mcp} endpoint.
 * This allows LLMs connected through an MCP Gateway to search, read, edit, and rebuild
 * documentation without human intervention.
 *
 * <p>Tool names mirror the equivalent REST API path segment one-for-one (e.g. {@code search}
 * for {@code /api/search}, {@code build-all} for {@code /api/build-all}) wherever a REST
 * equivalent exists; see {@code 057_html_saurus_mcp} (doc_SCIVICS002) for the full mapping.
 *
 * <h3>Supported tools:</h3>
 * <ul>
 *   <li>{@code resolve} — resolve a document id to its canonical served URL</li>
 *   <li>{@code search} — full-text search using Lucene</li>
 *   <li>{@code find-related} — TF-IDF (MoreLikeThis) similar documents, from pasted text
 *       rather than an existing document's path</li>
 *   <li>{@code related} — find similar documents using TF-IDF (MoreLikeThis)</li>
 *   <li>{@code search-semantic} — embedding-based semantic search by query</li>
 *   <li>{@code related-semantic} — precomputed embedding-based neighbours of a document</li>
 *   <li>{@code prerequisites} — find the documents this one requires, from its
 *       {@code ## 参考文献} section (a directed, author-declared relation, not similarity)</li>
 *   <li>{@code prerequisite-of} — find the documents that name this one as a prerequisite (the
 *       reverse of {@code prerequisites}), derived from every document's {@code ## 参考文献}</li>
 *   <li>{@code siblings} — documents in the same grouping directory (directory position,
 *       not similarity)</li>
 *   <li>{@code list-documents} — list all documents in the navigation tree</li>
 *   <li>{@code read-document} — read raw Markdown source of a document</li>
 *   <li>{@code edit-document} — write or update a Markdown document</li>
 *   <li>{@code build-html} — regenerate the pages of one project's changed documents</li>
 *   <li>{@code build-html-full} — regenerate every page of one project</li>
 *   <li>{@code build-index} — regenerate the full-text index for one project</li>
 *   <li>{@code build-embedding} — regenerate embedding vectors for one project</li>
 *   <li>{@code build-all} — {@code build-html}, {@code build-index}, and {@code build-embedding}
 *       in sequence for one project</li>
 *   <li>{@code reindex-all} — rebuild the full-text index for every project</li>
 *   <li>{@code scan-works-dir} — discover and build new (not yet known) projects</li>
 *   <li>{@code update-all-projects} — discover new projects, then regenerate HTML, index and
 *       embedding vectors for every project</li>
 *   <li>{@code navbar-labels} — read a project's Docusaurus navbar labels</li>
 *   <li>{@code translate} — on-demand translation of one block of text</li>
 * </ul>
 */
class McpHandler {

    /** Builds one stage for a project (see {@code /api/build-<stage>/<project>}). */
    @FunctionalInterface
    interface StageBuilder {
        /**
         * Runs {@code stage} ({@code html}, {@code index}, {@code embedding}, or {@code all}) for
         * {@code project}. Returns elapsed milliseconds, or {@code null} if the project is unknown
         * or this stage is not available in the current server mode (e.g. per-stage builds in
         * single-project mode, which only supports {@code all}).
         */
        Long build(String project, String stage) throws Exception;
    }

    private static final String PROTOCOL_VERSION = "2024-11-05";
    private static final String SERVER_NAME = "html-saurus";
    private static final String SERVER_VERSION = "1.4.0";

    /**
     * Resolves a document reference (a document id or a path fragment) to an enriched hit map with
     * keys {@code id,title,path,srcPath,summary}; returns {@code null} when it cannot be resolved.
     */
    @FunctionalInterface
    interface DocRefResolver {
        Map<String, String> resolve(String ref);
    }

    private final Path docsDir;
    private final Supplier<ActorRef<LuceneSearcher>> searcher;
    private final Map<String, ActorRef<LuceneSearcher>> localeSearchers;
    private final DocRefResolver docRefResolver;
    private final BiFunction<String, String, List<Map<String, String>>> textRelatedResolver;
    private final Function<String, List<Map<String, String>>> semanticQueryResolver;
    private final Function<String, List<Map<String, String>>> semanticRelatedResolver;
    private final Function<String, List<Map<String, String>>> siblingsResolver;
    private final Function<String, List<Map<String, String>>> prerequisiteOfResolver;
    private final StageBuilder stageBuilder;
    private final Callable<Integer> reindexAllRunner;
    private final Callable<int[]> scanWorksDirRunner;
    private final Callable<Integer> updateAllProjectsRunner;
    private final Function<String, List<String>> navbarLabelsResolver;
    private final BiFunction<String, String, String> translateFn;

    private final ActorRef<McpSessions> sessions;

    /**
     * @param docsDir                 the docs/ directory containing raw Markdown source files
     * @param searcher                supplies the Lucene searcher actor full-text search starts from.
     *                                Read on each call rather than kept, because a scan that drops a
     *                                project closes that project's searcher actor.
     * @param localeSearchers         locale-specific searcher actors (may be empty)
     * @param docRefResolver          resolves a document id or path fragment to a hit map
     *                                ({@code id,title,path,srcPath,summary}); same resolver the
     *                                portal's {@code /api/resolve}/{@code /api/siblings}/
     *                                {@code /api/prerequisites} use. {@code null} in single-project
     *                                mode, where {@code resolve}/{@code siblings}/{@code prerequisites}
     *                                are unavailable.
     * @param textRelatedResolver     TF-IDF (MoreLikeThis) hits for pasted text, given
     *                                {@code (text, locale)}; same aggregation {@code /api/find-related}
     *                                uses. {@code locale} may be blank/unknown, meaning "all locales".
     * @param semanticQueryResolver   embedding-based hits for a query string; same as
     *                                {@code /api/search-semantic}
     * @param semanticRelatedResolver precomputed embedding-based neighbours for a served document
     *                                path; same as {@code /api/related-semantic}
     * @param siblingsResolver        documents in the same grouping directory as a document id or
     *                                path fragment; same as {@code /api/siblings}. {@code null} in
     *                                single-project mode.
     * @param prerequisiteOfResolver  documents whose own {@code ## 参考文献} section names this
     *                                document as a prerequisite — the reverse of
     *                                {@code prerequisites}; same as {@code /api/prerequisite-of}.
     *                                {@code null} in single-project mode.
     * @param stageBuilder            runs one build stage for a project; same as
     *                                {@code /api/build-<stage>/<project>}. In single-project mode,
     *                                only the {@code all} stage is available (ignoring the project
     *                                argument), matching that mode's {@code /api/build-all}.
     * @param reindexAllRunner        rebuilds the full-text index for every project, returning the
     *                                project count; same as {@code /api/reindex-all}. {@code null}
     *                                in single-project mode.
     * @param scanWorksDirRunner      discovers and builds new projects under the works directory and
     *                                drops the ones whose directory is gone, returning
     *                                {@code {total, added, removed}}; same as
     *                                {@code /api/scan-works-dir}. {@code null} in single-project mode.
     * @param updateAllProjectsRunner rescans the works directory and then rebuilds the HTML, index
     *                                and embedding of every project, returning the project count;
     *                                the work {@code /api/update-all-projects-async} starts in the
     *                                background, run to completion here. {@code null} in
     *                                single-project mode.
     * @param navbarLabelsResolver    a project's Docusaurus navbar labels, or {@code null} if the
     *                                project is unknown; same as {@code /api/navbar-labels/<project>}.
     *                                {@code null} in single-project mode.
     * @param translateFn             translates one block of text to a target language, given
     *                                {@code (text, lang)}, returning {@code null} on failure; same
     *                                as {@code /api/translate}.
     */
    McpHandler(Path docsDir, Supplier<ActorRef<LuceneSearcher>> searcher,
               Map<String, ActorRef<LuceneSearcher>> localeSearchers, DocRefResolver docRefResolver,
               BiFunction<String, String, List<Map<String, String>>> textRelatedResolver,
               Function<String, List<Map<String, String>>> semanticQueryResolver,
               Function<String, List<Map<String, String>>> semanticRelatedResolver,
               Function<String, List<Map<String, String>>> siblingsResolver,
               Function<String, List<Map<String, String>>> prerequisiteOfResolver,
               StageBuilder stageBuilder,
               Callable<Integer> reindexAllRunner,
               Callable<int[]> scanWorksDirRunner,
               Callable<Integer> updateAllProjectsRunner,
               Function<String, List<String>> navbarLabelsResolver,
               BiFunction<String, String, String> translateFn,
               ActorRef<McpSessions> sessions) {
        this.sessions = sessions;
        this.docsDir = docsDir;
        this.searcher = searcher;
        this.localeSearchers = localeSearchers != null ? localeSearchers : Map.of();
        this.docRefResolver = docRefResolver;
        this.textRelatedResolver = textRelatedResolver;
        this.semanticQueryResolver = semanticQueryResolver;
        this.semanticRelatedResolver = semanticRelatedResolver;
        this.siblingsResolver = siblingsResolver;
        this.prerequisiteOfResolver = prerequisiteOfResolver;
        this.stageBuilder = stageBuilder;
        this.reindexAllRunner = reindexAllRunner;
        this.scanWorksDirRunner = scanWorksDirRunner;
        this.updateAllProjectsRunner = updateAllProjectsRunner;
        this.navbarLabelsResolver = navbarLabelsResolver;
        this.translateFn = translateFn;
    }

    /**
     * Handles an HTTP exchange on the {@code /mcp} endpoint.
     * Only POST requests are accepted; all others receive 405.
     */
    void handle(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            HttpUtils.respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }

        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, Object> request;
        try {
            request = McpJsonParser.parseObject(body);
        } catch (Exception e) {
            respondJsonRpc(ex, null, errorJson(-32700, "Parse error: " + e.getMessage()), null);
            return;
        }

        String method = McpJsonParser.getString(request, "method");
        Number id = McpJsonParser.getNumber(request, "id");
        Map<String, Object> params = McpJsonParser.getMap(request, "params");

        // Read session from header
        String sessionId = ex.getRequestHeaders().getFirst("Mcp-Session-Id");

        String result;
        String newSessionId = null;

        try {
            result = switch (method) {
                case "initialize" -> {
                    newSessionId = sessions.ask(McpSessions::open).join();
                    yield handleInitialize();
                }
                case "notifications/initialized" -> {
                    respondNoContent(ex);
                    yield null; // already responded
                }
                case "tools/list" -> handleToolsList();
                case "tools/call" -> handleToolsCall(params);
                default -> errorJson(-32601, "Method not found: " + method);
            };
        } catch (Exception e) {
            result = errorJson(-32603, "Internal error: " + e.getMessage());
        }

        if (result != null) {
            boolean isError = result.startsWith("{\"code\":");
            if (isError) {
                respondJsonRpc(ex, id, null, result);
            } else {
                respondJsonRpc(ex, id, result, null);
            }

            // Set session header for initialize response
            if (newSessionId != null) {
                // Already sent via respondJsonRpc with header - need to handle differently
            }
        }
    }

    // ---- MCP method handlers ----

    private String handleInitialize() {
        return """
            {"protocolVersion":"%s","capabilities":{"tools":{}},"serverInfo":{"name":"%s","version":"%s"}}"""
            .formatted(PROTOCOL_VERSION, SERVER_NAME, SERVER_VERSION);
    }

    private String handleToolsList() {
        return "{\"tools\":[" + String.join(",",
            toolDef("resolve",
                "Resolve a document id (or path fragment) to its canonical served URL. Deterministic id-to-URL match (exact/partial path), not a similarity search.",
                """
                {"type":"object","properties":{"id":{"type":"string","description":"Document id, or a fragment of its path"}},"required":["id"]}"""),
            toolDef("search",
                "Search documents using full-text search. Returns titles, paths, and summaries.",
                """
                {"type":"object","properties":{"query":{"type":"string","description":"Search query"},"locale":{"type":"string","description":"Locale code (e.g. ja, en). Optional."},"max_results":{"type":"integer","description":"Maximum results to return (default 20)"}},"required":["query"]}"""),
            toolDef("find-related",
                "Find documents similar to a given piece of text using TF-IDF (MoreLikeThis). Useful for discovering related topics before a document has been saved anywhere (e.g. a draft or fragment).",
                """
                {"type":"object","properties":{"text":{"type":"string","description":"The text to find related documents for"},"locale":{"type":"string","description":"Locale code (e.g. ja, en). Optional."},"max_results":{"type":"integer","description":"Maximum results to return (default 5)"}},"required":["text"]}"""),
            toolDef("related",
                "Find documents similar to a given document using TF-IDF (MoreLikeThis). Useful for discovering related topics.",
                """
                {"type":"object","properties":{"path":{"type":"string","description":"The document's served path, as returned by other tools' \\"path\\" field (e.g. '/Guide/Auth.html'), not a .md source path"},"max_results":{"type":"integer","description":"Maximum results to return (default 5)"}},"required":["path"]}"""),
            toolDef("search-semantic",
                "Search documents using embedding-based semantic similarity. Finds conceptually related documents even when the query does not share the same keywords as the document text.",
                """
                {"type":"object","properties":{"query":{"type":"string","description":"Search query"},"max_results":{"type":"integer","description":"Maximum results to return (default 20)"}},"required":["query"]}"""),
            toolDef("related-semantic",
                "Find documents that are semantically similar to a given document, using precomputed embedding vectors. Complements related (TF-IDF) with a different, meaning-based notion of similarity.",
                """
                {"type":"object","properties":{"path":{"type":"string","description":"The document's served path, as returned by other tools' \\"path\\" field (e.g. '/Guide/Auth.html'), not a .md source path"},"max_results":{"type":"integer","description":"Maximum results to return (default 5)"}},"required":["path"]}"""),
            toolDef("prerequisites",
                "Find the documents that must be understood before this one, from its \"## 参考文献\" section. This is a directed, author-declared \"read this first\" relation, not a similarity score: it can point to a document that shares no vocabulary with this one, and it does not imply the reverse relation. Portal mode only.",
                """
                {"type":"object","properties":{"id":{"type":"string","description":"Document id, or a fragment of its path, identifying the document whose prerequisites to look up"}},"required":["id"]}"""),
            toolDef("prerequisite-of",
                "Find the documents that name this one as a prerequisite in their own \"## 参考文献\" section — the reverse of prerequisites. Derived from every document's \"## 参考文献\" at index-build time, not read live, so a very recent edit elsewhere may not be reflected yet. Portal mode only.",
                """
                {"type":"object","properties":{"id":{"type":"string","description":"Document id, or a fragment of its path, identifying the document whose \\"referenced by\\" list to look up"}},"required":["id"]}"""),
            toolDef("siblings",
                "Find documents in the same grouping directory as a given document — directory position, not similarity. Portal mode only.",
                """
                {"type":"object","properties":{"id":{"type":"string","description":"Document id, or a fragment of its path, identifying the document whose siblings to find"}},"required":["id"]}"""),
            toolDef("list-documents",
                "List all Markdown documents in the docs directory with their relative paths.",
                """
                {"type":"object","properties":{"directory":{"type":"string","description":"Subdirectory to list (relative to docs root). Optional, defaults to root."}},"required":[]}"""),
            toolDef("read-document",
                "Read the raw Markdown source of a document by its relative path.",
                """
                {"type":"object","properties":{"path":{"type":"string","description":"Relative path to the .md file (e.g. 'ai-toolkit/010_concepts/010_AiToolkitConcept_260403_oo01/010_AiToolkitConcept_260403_oo01.md')"}},"required":["path"]}"""),
            toolDef("edit-document",
                "Create or update a Markdown document. Writes the given content to the specified path.",
                """
                {"type":"object","properties":{"path":{"type":"string","description":"Relative path to the .md file"},"content":{"type":"string","description":"The full Markdown content to write"}},"required":["path","content"]}"""),
            toolDef("build-html",
                "Regenerate static HTML for one project: the pages of the documents that changed, and the sidebar of all.",
                """
                {"type":"object","properties":{"project":{"type":"string","description":"Project name. Required in portal mode; ignored in single-project mode."}},"required":[]}"""),
            toolDef("build-html-full",
                "Regenerate static HTML for one project, every page of it.",
                """
                {"type":"object","properties":{"project":{"type":"string","description":"Project name. Required in portal mode; ignored in single-project mode."}},"required":[]}"""),
            toolDef("build-index",
                "Regenerate the full-text (Lucene) index for one project.",
                """
                {"type":"object","properties":{"project":{"type":"string","description":"Project name. Required in portal mode; ignored in single-project mode."}},"required":[]}"""),
            toolDef("build-embedding",
                "Regenerate embedding vectors for one project.",
                """
                {"type":"object","properties":{"project":{"type":"string","description":"Project name. Required in portal mode; ignored in single-project mode."}},"required":[]}"""),
            toolDef("build-all",
                "Regenerate static HTML, the full-text index, and embedding vectors for one project, in that order.",
                """
                {"type":"object","properties":{"project":{"type":"string","description":"Project name. Required in portal mode; ignored in single-project mode."}},"required":[]}"""),
            toolDef("reindex-all",
                "Rebuild the full-text index for every project (embedding vectors are not touched). Portal mode only.",
                """
                {"type":"object","properties":{},"required":[]}"""),
            toolDef("scan-works-dir",
                "Rescan the works directory: build and index each project subdirectory not yet known to this server, and drop each known project whose directory is gone (renamed or deleted). Projects that are still there are left untouched. Portal mode only.",
                """
                {"type":"object","properties":{},"required":[]}"""),
            toolDef("update-all-projects",
                "Bring the whole portal up to date: rescan the works directory for new projects, then regenerate static HTML, the full-text index and embedding vectors for every project. Runs to completion before answering, which takes tens of minutes on a large portal. Portal mode only.",
                """
                {"type":"object","properties":{},"required":[]}"""),
            toolDef("navbar-labels",
                "Read a project's navbar labels, re-read live from its docusaurus.config.ts/js or html-saurus.yaml. Portal mode only.",
                """
                {"type":"object","properties":{"project":{"type":"string","description":"Project name"}},"required":["project"]}"""),
            toolDef("translate",
                "Translate one block of text (a paragraph, heading, list item, or table row) to a target language.",
                """
                {"type":"object","properties":{"text":{"type":"string","description":"Source text to translate (one block)"},"lang":{"type":"string","description":"Target language name (e.g. Japanese, English)"}},"required":["text","lang"]}""")
        ) + "]}";
    }

    private String handleToolsCall(Map<String, Object> params) throws Exception {
        if (params == null) return errorJson(-32602, "Missing params");
        String toolName = McpJsonParser.getString(params, "name");
        Map<String, Object> args = McpJsonParser.getMap(params, "arguments");
        if (args == null) args = Map.of();

        return switch (toolName) {
            case "resolve"             -> toolResolve(args);
            case "search"              -> toolSearch(args);
            case "find-related"        -> toolFindRelated(args);
            case "related"             -> toolRelated(args);
            case "search-semantic"     -> toolSearchSemantic(args);
            case "related-semantic"    -> toolRelatedSemantic(args);
            case "prerequisites"       -> toolPrerequisites(args);
            case "prerequisite-of"     -> toolPrerequisiteOf(args);
            case "siblings"            -> toolSiblings(args);
            case "list-documents"      -> toolListDocuments(args);
            case "read-document"       -> toolReadDocument(args);
            case "edit-document"       -> toolEditDocument(args);
            case "build-html"          -> toolBuildStage(args, "html");
            case "build-html-full"     -> toolBuildStage(args, "html-full");
            case "build-index"         -> toolBuildStage(args, "index");
            case "build-embedding"     -> toolBuildStage(args, "embedding");
            case "build-all"           -> toolBuildStage(args, "all");
            case "reindex-all"         -> toolReindexAll();
            case "scan-works-dir"      -> toolScanWorksDir();
            case "update-all-projects" -> toolUpdateAllProjects();
            case "navbar-labels"       -> toolNavbarLabels(args);
            case "translate"           -> toolTranslate(args);
            case null -> errorJson(-32602, "Missing tool name");
            default -> errorJson(-32602, "Unknown tool: " + toolName);
        };
    }

    // ---- Tool implementations ----

    private String toolResolve(Map<String, Object> args) {
        String ref = McpJsonParser.getString(args, "id");
        if (ref == null || ref.isBlank()) {
            return toolError("Id is required");
        }
        if (docRefResolver == null) {
            return toolError("resolve is not available in single-project mode");
        }
        Map<String, String> hit = docRefResolver.resolve(ref);
        if (hit == null) {
            return toolError("Document not found: " + ref);
        }
        return toolResult(formatHitList(List.of(hit), "", "Resolved"));
    }

    private String toolSearch(Map<String, Object> args) throws Exception {
        String query = McpJsonParser.getString(args, "query");
        if (query == null || query.isBlank()) {
            return toolError("Query is required");
        }
        String locale = McpJsonParser.getString(args, "locale");
        Number maxNum = McpJsonParser.getNumber(args, "max_results");
        int maxResults = maxNum != null ? maxNum.intValue() : 20;

        List<LuceneSearcher.Hit> hits;
        if (locale != null && !locale.isEmpty() && localeSearchers.containsKey(locale)) {
            // Locale explicitly specified: use that searcher only
            ActorRef<LuceneSearcher> locRef = localeSearchers.get(locale);
            hits = locRef.ask(s -> { try { return s.search(query, maxResults); } catch (Exception e) { throw new RuntimeException(e); } }).join();
        } else {
            // No locale: aggregate across default + all project searchers
            List<ActorRef<LuceneSearcher>> all = new java.util.ArrayList<>();
            ActorRef<LuceneSearcher> first = searcher.get();
            if (first != null) all.add(first);
            all.addAll(localeSearchers.values());

            var seen = new java.util.LinkedHashSet<String>();
            hits = new java.util.ArrayList<>();
            for (ActorRef<LuceneSearcher> sRef : all) {
                for (LuceneSearcher.Hit h : sRef.ask(s -> { try { return s.search(query, maxResults); } catch (Exception e) { throw new RuntimeException(e); } }).join()) {
                    if (seen.add(h.path())) hits.add(h);
                }
            }
            // A page that has the name asked for comes before one that mentions it, whichever project each is in.
            hits.sort(java.util.Comparator.comparingInt((LuceneSearcher.Hit h) -> LuceneQueryBuilder.nameRank(h.score())).reversed());
            if (hits.size() > maxResults) hits = hits.subList(0, maxResults);
        }

        var sb = new StringBuilder();
        if (hits.isEmpty()) {
            sb.append("No results found for: ").append(query);
        } else {
            sb.append("Found ").append(hits.size()).append(" result(s):\n\n");
            for (var hit : hits) {
                sb.append("- **").append(hit.title()).append("**\n");
                sb.append("  Path: ").append(hit.path()).append("\n");
                if (!hit.summary().isEmpty()) {
                    sb.append("  Summary: ").append(hit.summary()).append("\n");
                }
                sb.append("\n");
            }
        }
        return toolResult(sb.toString());
    }

    private String toolListDocuments(Map<String, Object> args) throws IOException {
        String subdir = McpJsonParser.getString(args, "directory");
        Path target = docsDir;
        if (subdir != null && !subdir.isEmpty()) {
            target = docsDir.resolve(subdir).normalize();
            if (!target.startsWith(docsDir)) {
                return toolError("Path traversal not allowed");
            }
        }
        if (!Files.isDirectory(target)) {
            return toolError("Directory not found: " + (subdir != null ? subdir : "docs/"));
        }

        var sb = new StringBuilder();
        sb.append("Documents in: ").append(subdir != null && !subdir.isEmpty() ? subdir : "(root)").append("\n\n");

        try (Stream<Path> walk = Files.walk(target)) {
            walk.filter(p -> p.toString().endsWith(".md"))
                .filter(p -> !HiddenPaths.isHiddenUnder(docsDir, p))
                .sorted()
                .forEach(p -> {
                    Path rel = docsDir.relativize(p);
                    try {
                        String content = Files.readString(p, StandardCharsets.UTF_8);
                        String title = extractTitle(content);
                        sb.append("- ").append(rel);
                        if (title != null) sb.append("  (").append(title).append(")");
                        sb.append("\n");
                    } catch (IOException e) {
                        sb.append("- ").append(rel).append("  [read error]\n");
                    }
                });
        }

        return toolResult(sb.toString());
    }

    private String toolReadDocument(Map<String, Object> args) throws IOException {
        String pathStr = McpJsonParser.getString(args, "path");
        if (pathStr == null || pathStr.isEmpty()) {
            return toolError("Path is required");
        }

        Path file = docsDir.resolve(pathStr).normalize();
        if (!file.startsWith(docsDir)) {
            return toolError("Path traversal not allowed");
        }
        if (!Files.exists(file)) {
            return toolError("File not found: " + pathStr);
        }

        String content = Files.readString(file, StandardCharsets.UTF_8);
        return toolResult(content);
    }

    private String toolEditDocument(Map<String, Object> args) throws IOException {
        String pathStr = McpJsonParser.getString(args, "path");
        String content = McpJsonParser.getString(args, "content");
        if (pathStr == null || pathStr.isEmpty()) {
            return toolError("Path is required");
        }
        if (content == null) {
            return toolError("Content is required");
        }

        Path file = docsDir.resolve(pathStr).normalize();
        if (!file.startsWith(docsDir)) {
            return toolError("Path traversal not allowed");
        }

        // Create parent directories if needed
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);

        return toolResult("Document saved: " + pathStr + " (" + content.length() + " characters)");
    }

    private String toolRelated(Map<String, Object> args) throws Exception {
        String pathStr = McpJsonParser.getString(args, "path");
        if (pathStr == null || pathStr.isBlank()) {
            return toolError("Path is required");
        }
        Number maxNum = McpJsonParser.getNumber(args, "max_results");
        int maxResults = maxNum != null ? maxNum.intValue() : 5;

        // Try default searcher first, then all project/locale searchers until the doc is found
        List<ActorRef<LuceneSearcher>> candidates = new java.util.ArrayList<>();
        ActorRef<LuceneSearcher> first = searcher.get();
        if (first != null) candidates.add(first);
        candidates.addAll(localeSearchers.values());

        List<LuceneSearcher.Hit> hits = List.of();
        for (ActorRef<LuceneSearcher> sRef : candidates) {
            hits = sRef.ask(s -> { try { return s.moreLikeThis(pathStr, maxResults); } catch (Exception e) { throw new RuntimeException(e); } }).join();
            if (!hits.isEmpty()) break;
        }

        var sb = new StringBuilder();
        if (hits.isEmpty()) {
            sb.append("No related documents found for: ").append(pathStr);
        } else {
            sb.append("Related documents (").append(hits.size()).append("):\n\n");
            for (var hit : hits) {
                sb.append("- **").append(hit.title()).append("**\n");
                sb.append("  Path: ").append(hit.path()).append("\n");
                if (!hit.summary().isEmpty()) {
                    sb.append("  Summary: ").append(hit.summary()).append("\n");
                }
                sb.append("\n");
            }
        }
        return toolResult(sb.toString());
    }

    private String toolPrerequisites(Map<String, Object> args) throws IOException {
        String ref = McpJsonParser.getString(args, "id");
        if (ref == null || ref.isBlank()) {
            return toolError("Id is required");
        }
        if (docRefResolver == null) {
            return toolError("prerequisites is not available in single-project mode");
        }
        Map<String, String> self = docRefResolver.resolve(ref);
        if (self == null) {
            return toolError("Document not found: " + ref);
        }

        List<Map<String, String>> prereqs = new java.util.ArrayList<>();
        String srcPath = self.getOrDefault("srcPath", "");
        if (!srcPath.isBlank()) {
            String content = Files.readString(Path.of(srcPath), StandardCharsets.UTF_8);
            for (PrerequisiteSection.Ref prereqRef : PrerequisiteSection.extractRefs(content)) {
                Map<String, String> hit = docRefResolver.resolve(prereqRef.docId());
                if (hit != null) {
                    prereqs.add(PrerequisiteSection.withCategory(hit, prereqRef));
                }
            }
        }
        return toolResult(formatHitList(prereqs, "No prerequisite documents found for: " + ref, "Prerequisite documents"));
    }

    private String toolPrerequisiteOf(Map<String, Object> args) {
        String ref = McpJsonParser.getString(args, "id");
        if (ref == null || ref.isBlank()) {
            return toolError("Id is required");
        }
        if (prerequisiteOfResolver == null) {
            return toolError("prerequisite-of is not available in single-project mode");
        }
        List<Map<String, String>> hits = prerequisiteOfResolver.apply(ref);
        return toolResult(formatHitList(hits, "No documents reference: " + ref, "Referenced by"));
    }

    private String toolSiblings(Map<String, Object> args) {
        String ref = McpJsonParser.getString(args, "id");
        if (ref == null || ref.isBlank()) {
            return toolError("Id is required");
        }
        if (siblingsResolver == null) {
            return toolError("siblings is not available in single-project mode");
        }
        List<Map<String, String>> hits = siblingsResolver.apply(ref);
        return toolResult(formatHitList(hits, "No sibling documents found for: " + ref, "Sibling documents"));
    }

    private String toolFindRelated(Map<String, Object> args) {
        String text = McpJsonParser.getString(args, "text");
        if (text == null || text.isBlank()) {
            return toolError("Text is required");
        }
        String locale = McpJsonParser.getString(args, "locale");
        Number maxNum = McpJsonParser.getNumber(args, "max_results");
        int maxResults = maxNum != null ? maxNum.intValue() : 5;

        List<Map<String, String>> hits = textRelatedResolver != null
            ? textRelatedResolver.apply(text, locale) : List.of();
        if (hits.size() > maxResults) hits = hits.subList(0, maxResults);
        return toolResult(formatHitList(hits, "No related documents found for: " + text, "Related documents"));
    }

    private String toolSearchSemantic(Map<String, Object> args) {
        String query = McpJsonParser.getString(args, "query");
        if (query == null || query.isBlank()) {
            return toolError("Query is required");
        }
        Number maxNum = McpJsonParser.getNumber(args, "max_results");
        int maxResults = maxNum != null ? maxNum.intValue() : 20;

        List<Map<String, String>> hits = semanticQueryResolver != null
            ? semanticQueryResolver.apply(query) : List.of();
        if (hits.size() > maxResults) hits = hits.subList(0, maxResults);
        return toolResult(formatHitList(hits, "No results found for: " + query, "Found"));
    }

    private String toolRelatedSemantic(Map<String, Object> args) {
        String pathStr = McpJsonParser.getString(args, "path");
        if (pathStr == null || pathStr.isBlank()) {
            return toolError("Path is required");
        }
        Number maxNum = McpJsonParser.getNumber(args, "max_results");
        int maxResults = maxNum != null ? maxNum.intValue() : 5;

        List<Map<String, String>> hits = semanticRelatedResolver != null
            ? semanticRelatedResolver.apply(pathStr) : List.of();
        if (hits.size() > maxResults) hits = hits.subList(0, maxResults);
        return toolResult(formatHitList(hits, "No related documents found for: " + pathStr, "Related documents"));
    }

    private String toolBuildStage(Map<String, Object> args, String stage) {
        String project = McpJsonParser.getString(args, "project");
        if (project == null) project = "";
        try {
            Long ms = stageBuilder.build(project, stage);
            if (ms == null) {
                return toolError("Not available: unknown project, or '" + stage
                    + "' is not supported in this server mode" + (project.isBlank() ? "" : " (project: " + project + ")"));
            }
            return toolResult("Build stage '" + stage + "' completed"
                + (project.isBlank() ? "" : " for " + project) + " in " + ms + " ms.");
        } catch (Exception e) {
            return toolError("Build stage '" + stage + "' failed: " + e.getMessage());
        }
    }

    private String toolReindexAll() {
        if (reindexAllRunner == null) {
            return toolError("reindex-all is not available in single-project mode");
        }
        try {
            int total = reindexAllRunner.call();
            return toolResult("Reindexed " + total + " project(s).");
        } catch (Exception e) {
            return toolError("Reindex failed: " + e.getMessage());
        }
    }

    private String toolScanWorksDir() {
        if (scanWorksDirRunner == null) {
            return toolError("scan-works-dir is not available in single-project mode");
        }
        try {
            int[] result = scanWorksDirRunner.call();
            return toolResult("Scan complete: " + result[0] + " total project(s), " + result[1]
                    + " newly added, " + result[2] + " removed.");
        } catch (Exception e) {
            return toolError("Scan failed: " + e.getMessage());
        }
    }

    private String toolUpdateAllProjects() {
        if (updateAllProjectsRunner == null) {
            return toolError("update-all-projects is not available in single-project mode");
        }
        try {
            int total = updateAllProjectsRunner.call();
            return toolResult("Updated " + total + " project(s): HTML, full-text index and embedding vectors.");
        } catch (Exception e) {
            return toolError("Update all projects failed: " + e.getMessage());
        }
    }

    private String toolNavbarLabels(Map<String, Object> args) {
        String project = McpJsonParser.getString(args, "project");
        if (project == null || project.isBlank()) {
            return toolError("project is required");
        }
        if (navbarLabelsResolver == null) {
            return toolError("navbar-labels is not available in single-project mode");
        }
        List<String> labels = navbarLabelsResolver.apply(project);
        if (labels == null) {
            return toolError("Project not found: " + project);
        }
        if (labels.isEmpty()) {
            return toolResult("No navbar labels found for project: " + project);
        }
        var sb = new StringBuilder("Navbar labels for ").append(project).append(":\n");
        for (String label : labels) sb.append("- ").append(label).append("\n");
        return toolResult(sb.toString());
    }

    private String toolTranslate(Map<String, Object> args) {
        String text = McpJsonParser.getString(args, "text");
        String lang = McpJsonParser.getString(args, "lang");
        if (text == null || text.isBlank()) {
            return toolError("text is required");
        }
        if (lang == null || lang.isBlank()) {
            return toolError("lang is required");
        }
        if (translateFn == null) {
            return toolError("translate is not available");
        }
        String result = translateFn.apply(text, lang);
        if (result == null) {
            return toolError("Translation failed");
        }
        return toolResult(result);
    }

    // ---- Helpers ----

    /**
     * Formats a list of {@code {title,path,summary,...}} hit maps as bullet points, or
     * {@code emptyMessage} when {@code hits} is empty. A {@code Category:} line is printed only
     * when the hit map's {@code "category"} value is present and non-empty (uncategorized
     * {@code /api/prerequisites} entries carry {@code category=""} and print no line; hits from
     * other tools never set the key at all and are unaffected).
     *
     * <p>Package-private (not {@code private}) so {@link McpHandlerFormatHitListTest} can call it
     * directly without a server/IO fixture.
     */
    static String formatHitList(List<Map<String, String>> hits, String emptyMessage, String foundLabel) {
        var sb = new StringBuilder();
        if (hits.isEmpty()) {
            sb.append(emptyMessage);
        } else {
            sb.append(foundLabel).append(" (").append(hits.size()).append("):\n\n");
            for (var hit : hits) {
                sb.append("- **").append(hit.getOrDefault("title", "")).append("**\n");
                sb.append("  Path: ").append(hit.getOrDefault("path", "")).append("\n");
                String category = hit.get("category");
                if (category != null && !category.isEmpty()) {
                    sb.append("  Category: ").append(category).append("\n");
                }
                String summary = hit.getOrDefault("summary", "");
                if (!summary.isEmpty()) {
                    sb.append("  Summary: ").append(summary).append("\n");
                }
                sb.append("\n");
            }
        }
        return sb.toString();
    }

    /** Extracts the title from YAML frontmatter or the first heading. */
    private String extractTitle(String markdown) {
        if (markdown.startsWith("---")) {
            int end = markdown.indexOf("---", 3);
            if (end > 0) {
                String fm = markdown.substring(3, end);
                for (String line : fm.split("\n")) {
                    line = line.trim();
                    if (line.startsWith("title:")) {
                        String val = line.substring(6).trim();
                        if (val.startsWith("\"") && val.endsWith("\"")) val = val.substring(1, val.length() - 1);
                        if (val.startsWith("'") && val.endsWith("'")) val = val.substring(1, val.length() - 1);
                        return val;
                    }
                }
            }
        }
        // Fallback: first # heading
        for (String line : markdown.split("\n")) {
            if (line.startsWith("# ")) return line.substring(2).trim();
        }
        return null;
    }

    private static String toolDef(String name, String description, String inputSchema) {
        return "{\"name\":" + HttpUtils.jsonStr(name)
             + ",\"description\":" + HttpUtils.jsonStr(description)
             + ",\"inputSchema\":" + inputSchema + "}";
    }

    private static String toolResult(String text) {
        return "{\"content\":[{\"type\":\"text\",\"text\":" + HttpUtils.jsonStr(text) + "}],\"isError\":false}";
    }

    private static String toolError(String message) {
        return "{\"content\":[{\"type\":\"text\",\"text\":" + HttpUtils.jsonStr(message) + "}],\"isError\":true}";
    }

    private static String errorJson(int code, String message) {
        return "{\"code\":" + code + ",\"message\":" + HttpUtils.jsonStr(message) + "}";
    }

    private void respondJsonRpc(HttpExchange ex, Number id, String result, String error) throws IOException {
        var sb = new StringBuilder("{\"jsonrpc\":\"2.0\"");
        if (id != null) {
            sb.append(",\"id\":").append(id.longValue());
        } else {
            sb.append(",\"id\":null");
        }
        if (error != null) {
            sb.append(",\"error\":").append(error);
        } else {
            sb.append(",\"result\":").append(result);
        }
        sb.append("}");

        // Set session ID header if we have one in the sessions map
        String lastSession = sessions.ask(McpSessions::newest).join();
        if (lastSession != null) {
            ex.getResponseHeaders().set("Mcp-Session-Id", lastSession);
        }

        HttpUtils.respond(ex, 200, "application/json", sb.toString());
    }

    private void respondNoContent(HttpExchange ex) throws IOException {
        ex.sendResponseHeaders(204, -1);
        ex.close();
    }
}
