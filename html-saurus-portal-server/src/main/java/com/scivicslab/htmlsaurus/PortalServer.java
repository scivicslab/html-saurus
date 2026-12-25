package com.scivicslab.htmlsaurus;

import com.scivicslab.gpubroker.client.GpuBrokerClient;
import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.apache.lucene.analysis.ja.JapaneseAnalyzer;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.MultiReader;
import org.apache.lucene.queries.mlt.MoreLikeThis;
import org.apache.lucene.queryparser.classic.MultiFieldQueryParser;
import org.apache.lucene.search.IndexSearcher;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

/**
 * HTTP server that hosts a unified documentation portal for multiple Docusaurus projects.
 *
 * <p>Provides a portal index page listing all discovered projects, cross-project full-text search
 * (both JSON API and server-side rendered HTML), per-project search endpoints, per-project
 * static file serving, and on-demand build triggers via REST API.
 */
public class PortalServer implements PortalReads {

    /** Represents a single Docusaurus project with its name, root directory, static output, search index paths, and default locale. */
    record Project(String name, Path projectDir, Path staticDir, Path indexDir, String defaultLocale) {}

    /** The portal's own 32x32 icon. The portal page declares it inline as a data: URL and
     *  {@link #serveFavicon} hands out the same bytes at {@code /favicon.ico}. */
    private static final String PORTAL_FAVICON_BASE64 =
            "iVBORw0KGgoAAAANSUhEUgAAACAAAAAgCAYAAABzenr0AAABhmlDQ1BJQ0MgcHJvZmlsZQAAKJF9kb1Lw1AUxU9TpSIVBwuKOGSoulgEFXGsVShChVArtOpg8tIPoUlDkuLiKLgWHPxYrDq4OOvq4CoIgh8g/gHipOgiJd6XFFrEeOHxfpx3z+G9+wChXmaa1REHNN0208mEmM2tiKFXBBBCP8YxKjPLmJWkFHzr6566qe5iPMu/78/qUfMWAwIicZwZpk28Tjy9aRuc94kjrCSrxOfEYyZdkPiR64rHb5yLLgs8M2Jm0nPEEWKx2MZKG7OSqRFPEUdVTad8IeuxynmLs1ausuY9+QvDeX15ieu0hpDEAhYhQYSCKjZQho0Y7TopFtJ0nvDxD7p+iVwKuTbAyDGPCjTIrh/8D37P1ipMTnhJ4QTQ+eI4H8NAaBdo1Bzn+9hxGidA8Bm40lv+Sh2Y+SS91tKiR0DvNnBx3dKUPeByBxh4MmRTdqUgLaFQAN7P6JtyQN8t0L3qza15jtMHIEOzSt0AB4fASJGy13ze3dU+t397mvP7AcbGcsiTQsldAAAABmJLR0QA/wD/AP+gvaeTAAAACXBIWXMAAAsTAAALEwEAmpwYAAAAB3RJTUUH6gEHFzIFX8+WRgAAABl0RVh0Q29tbWVudABDcmVhdGVkIHdpdGggR0lNUFeBDhcAAATTSURBVFjDxZfNjiRHFYW/cyOyut24Zc9gPBYW5glY8Qps2PGm3ltixQuw9gKQkYwAMQis8UxlZtzD4kZWVyPBjHszJZWUmVWlOHH+bpQy07zHV/CeX/0pP3r5Ovn21QCBZBDz7UfPJCOBAUVdH89ftBMfxfI0AF/+YeWPrwfqQBg1QzfREjUTARFJhGlRi0ck0Uxr0GQ+753f3P3kaRK82QELJ5DCBifYwinSkBa2SMCG9PzcxciGny6BE5xCMhYoVVTnlCLNcRkCh5ADZ2JBqgA93YRDkCBPgS9s1FtZz9MHG8yd68KM/Q4m/Nv3gz+9GmWqMMgo4M//fsPLzcRS2qtTPmgmmokOmn64XYKPb3rtOEHSRa63AvjttxtfvxnQymjRykhff3fm1W7UTZwgFmgtoZfh2gQVLekb3C8f0oBEtADb78bAusM2RLMJhBWgJPeSwQEM44CU0KC84BI5JTJNTkN0Q2apxrswkAljB7pguOhDxJj3USAkk4KQyVGLhUBRXvA0YFISdgeFfgLYE77b8mFlFT+vzoPX50Eb0LppCa2ZdU3WLVFCJCiTsLmJqN+m8KhNOmojHPSnZwquYvjVNyu/++dOHFp303ry+798z8tZOHEyywL9lHzz95V1JCygG9Bi+pK8eHbHB3edHK74ZUngFAjGVUydVxL867XJvaIS6KABDzF2VVZDZEDukHs9l6oJI8QewbYmt7e1mHMaLSv4FnhKpUrxA4AcsO+VtARaFXYttAlT3T5UwHIHb6oWCeNWVHuIHBBTew4DZjWOszyTRxsdAMYO2wqti1Z7B8RYa6FC6+LGJkeZLXZQE949E1HpyEiIWUj5UMHiaMv/iuHYzHqumFRESo6xidzmPUJUEnKrRbM9gDhAeZRcDl9M6KzYZU5vmLnQBOBR2u6XD4uJ3GCs5YuUGTNq3sFbbelIVITQ0ARQ/Z9hNOYGZgviY4N67IH1DIuFD240AWxgTKOMNJgRG0V5bpXtbHWvPOaCZw7LGw5QPEzGvGYgN9jX0qVP+qGSkducWpey0WVHXHlAE0ANqWNQJbaJFFE61lAy9EcM7Fw8kIbFIMS+wlh9yEVTRez5z2/YzzvqRj2JG4jFfP7jzrP7jhaqSxajSH79ycLSyheaTPzsg/5Ygm3lQr9mF4zVjO3SCmhmuN00bu8bcaqJ2BcTJ/P8+YnPPjrNwVWnn97NL1+cqiX/15nQA/btwZnOomtsBUIuSJrjWKoOsOo3Q+WPHMIuoatyXe33tkNp7mY7l655cCCTG3iDMYvIV4dKohpyIIis7+8lZ1Dl5TkN3wrAA7azr04qk+6cPTDvwWQTe0DXLKYA75Chiuc8bymqAFqqvPN/AeywrxW32mJJ8NMvbvl0XWgLLDfQT6bfQD/Vuy0QHdocRr/65JZfPLudLFXjfdiD/lYAyTSbZg3XdT81bn/UWOZiy1x8uTHLqRbvS03J5WQ+u1/44r7/8D8m3mA/zxRc9cBRmT6+WE5EKqB9eiCOHVtP+2fkFNt5HpdyygBcleIVO74M7IPqfTsOm08E8PEdjHMtNEJElH4xzwB7QDTXeSBgNGitpmhrdfzKATc/fH2UmT6fzV//kVe78uS0gGg24IO5Hl9L1W6f3jVCTwDwPv8d/weaTSqA/w1bXgAAAABJRU5ErkJggg==";

    /** The projects, in list order, and the locale of each searcher key; scans change them while requests read them. */
    private final ActorRef<ProjectRegistry> registry;
    /** The semantic index and the backward prerequisite index, replaced as a whole when they are rebuilt. */
    private final ActorRef<DerivedIndexes> derived;
    /** The portal's actor system, which is also its node of the distributed actor system (ActorNodesForWorkspaceAndPortal_261118_oo01). */
    private final com.scivicslab.pojoactor.distributed.DistributedIIActorSystem searcherSystem;
    /** The searchers, held in one place: the children of the actor "searchers" (ActorNodesForWorkspaceAndPortal_261118_oo01). */
    private final SearcherTree searcherTree;
    /** Every reader's map of the searchers: a read-only view of {@link #searcherTree}. */
    private final Map<String, ActorRef<LuceneSearcher>> searchers;
    /** The searcher the MCP handler starts from: the first of the searchers, read from the view each time it is asked for. */
    private ActorRef<LuceneSearcher> defaultSearcher() {
        return searchers.values().stream().findFirst().orElse(null);
    }
    private final int port;
    /** Page-conversion parallelism passed to every {@link Main#build} call this server makes
     *  (see {@code BuildParallelization_260822_oo01}); {@code <= 0} keeps {@link SiteBuilder}'s own default. */
    private final int threads;
    private final Path worksDir;
    /** The search-scopes file: a change reads it, edits it and writes it back as one step, served one at a time. */
    private final ActorRef<SearchScopesStore> scopesStore;
    /** What this server is showing, for {@code GET /api/activity}. */
    private final ActorRef<ActivityMonitor> activity;
    private McpHandler mcpHandler;
    /**
     * Precomputed semantic (embedding-based) related docs: portalPath -> list of {path,title,summary}.
     * Replaced wholesale by {@link #reloadSemanticIndex()}; read through the field every time.
     */
    /** Embedding client used to embed search queries at request time. */
    private final EmbeddingClient embed;
    /** Generation client used for on-demand paragraph translation. */
    private final TranslationClient translate;
    /** The blocking page-translation call, run by {@code askNow} so every block waits on a virtual thread of its own. */
    private final ActorRef<TranslateCall> translateCall;
    /** The blocking paragraph-join question, run the same way. */
    private final ActorRef<ChatCall> chatCall;
    /** The Revise panel's work: locating, proposals, write-back, records (RevisionPanel_261120_oo01). */
    private final RevisionService revision;
    /** Asks chat-ui conversations for the Revise panel's harder revisions (RevisionPanel_261120_oo01). */
    private final ChatAsk chatAsk;
    /** Whether two adjacent paragraphs are one sentence cut in two, for the page translation. */
    private final ParagraphJoinJudge joinJudge;
    /** On-disk cache of past translations, shared across all projects in the portal. */
    private final TranslationCache translationCache;
    private final TranslationCache joinCache;
    /**
     * Derived, in-memory reverse index of {@code ## 参考文献}: docId -> hit maps of documents
     * that name it as a prerequisite. Rebuilt from Markdown source on demand; never persisted —
     * see {@code PrerequisiteOf_260806_oo01} (doc_SCIVICS002/html-saurus/040_design).
     */
    /**
     * The backward direction of the {@code ## 参考文献} relation, or {@code null} while no one has
     * asked for it yet. Built on the first request rather than at startup: building it reads every
     * {@code .md} file of every project, and startup time should not depend on how many documents
     * happen to be in {@code works}. A build stage or a reindex replaces it outright, so an edit
     * published through either is visible from both directions.
     */
    /** Maximum results returned by semantic query search. */
    private static final int SEARCH_TOP_N = 20;

    /** One in-progress PDF import job per id, running as a named child actor of
     * {@link #searcherSystem} (see {@link PdfImportJobActor} — {@code Quarkus_260807_oo01}'s
     * "no raw Thread, no shared mutable state outside the actor mailbox" lesson applies directly
     * here). The job starts itself with {@code ref.tell(PdfImportJobActor::start)} right after
     * {@code /api/import/pdf/start} registers it, and runs to completion on its own actor thread —
     * independent of the browser connection that started it. */
    /** The PDF imports this process is running, and how far each has got
     *  ({@code WhereJobControlBelongs_260901_oo01}). Finished jobs stay readable for an hour so a
     *  browser that was away can still collect the outcome. */
    private final com.scivicslab.jobregistry.JobRegistry batchJobs;
    private static final java.util.logging.Logger EXPORT_LOGGER = java.util.logging.Logger.getLogger(PortalServer.class.getName());
    /** Lets one export rebuild a project's HTML at a time, and one scan of the works directory run at a time. */
    private final ActorRef<ProjectBuildGate> buildGate;
    /**
     * How an export rebuilds a project's HTML. The builder is the default; a test plugs in a rebuild it can hold up.
     */
    private final ActorRef<ExportBuilds> exportBuilds;

    /** Replaces how an export rebuilds a project's HTML; returns once the replacement is in place. */
    void replaceExportHtmlBuild(java.util.function.Function<Project, PdfExportJob.HtmlBuild> replacement) {
        exportBuilds.tell(b -> b.replace(replacement)).join();
    }
    /** The work directory of each export, so that the ones of jobs the registry forgot can be deleted. */
    private final com.scivicslab.pojoactor.core.ActorRef<ExportWorkDirectoryLedger> exportWorkDirectories;
    /** Number of not-yet-completed OCR pages {@link GpuBrokerOcrClient} allows in flight per
     *  backend before {@code client.submit} blocks the calling {@code PdfImportJobActor}'s
     *  thread -- generous relative to this codebase's actual concurrent-import-job count, since
     *  quarkus-gpu-broker's own {@code maxConcurrency} per node is the real bottleneck either way. */
    private static final int GPU_BROKER_TARGET_IN_FLIGHT = 10;

    /** The one quarkus-gpu-broker connection this portal uses -- for OCR and for video
     *  transcription alike -- or {@code null} when {@code GPU_BROKER_URL} is unset and every
     *  backend is called at its own fixed node instead. */
    private static final GpuBrokerClient GPU_BROKER = buildGpuBroker();

    /** Where the browser reaches this server; every URL written into a page or a redirect goes through it. */
    private final BasePath base;

    /** Whether the {@code /mcp} endpoint exists. */
    private final boolean mcpEnabled;

    /** The file whose text is shown at the top of the portal page, or null. */
    private final Path noticeFile;

    private static GpuBrokerClient buildGpuBroker() {
        String brokerUrl = System.getenv("GPU_BROKER_URL");
        return brokerUrl == null || brokerUrl.isBlank() ? null
            : new GpuBrokerClient(brokerUrl, "html-saurus", GPU_BROKER_TARGET_IN_FLIGHT);
    }

    /** OCR backends available to the Import tab, keyed by {@link OcrClient#backendId()}. Whether
     *  these call quarkus-gpu-broker or the fixed OCR nodes directly is decided once here, at
     *  construction, by {@code GPU_BROKER_URL} -- never per request, never as a runtime fallback
     *  from one to the other. See {@code GpuBrokerOcrIntegration_260820_oo01}. */
    private final Map<String, OcrClient> ocrClients = buildOcrClients();

    /** Video transcription for the Import tab, taking the same broker-or-direct decision the OCR
     *  backends take, at the same moment and from the same {@code GPU_BROKER_URL}. */
    private final TranscriptClient transcripts =
            new TranscriptClient(System.getenv("TRANSCRIPT_SERVER_URL"), GPU_BROKER);

    private static Map<String, OcrClient> buildOcrClients() {
        if (GPU_BROKER == null) {
            return Map.of(
                "yomitoku", new YomiTokuOcrClient(System.getenv("YOMITOKU_SERVER_URL")),
                "marker", new MarkerOcrClient(System.getenv("MARKER_SERVER_URL")),
                "yomitoku-marker", MergedOcrClient.direct(
                        System.getenv("YOMITOKU_SERVER_URL"), System.getenv("MARKER_SERVER_URL")),
                TextLayerOcrClient.BACKEND_ID, new TextLayerOcrClient()
            );
        }
        return Map.of(
            "yomitoku", new GpuBrokerOcrClient(GPU_BROKER, "yomitoku-ocr", "yomitoku",
                    YomiTokuOcrClient::buildRequest, YomiTokuOcrClient::parseResult),
            "marker", new GpuBrokerOcrClient(GPU_BROKER, "marker-ocr", "marker",
                    MarkerOcrClient::buildRequest, MarkerOcrClient::parseResult),
            "yomitoku-marker", MergedOcrClient.viaGpuBroker(GPU_BROKER),
            // Reads the PDF's own text; touches neither a GPU nor the broker.
            TextLayerOcrClient.BACKEND_ID, new TextLayerOcrClient()
        );
    }

    /**
     * @param worksDir    root directory containing all Docusaurus projects (used for reload)
     * @param projectDirs list of Docusaurus project root directories to serve
     * @param port        HTTP port to listen on (0 for a system-assigned port)
     * @param threads     page-conversion parallelism for every build this server triggers; {@code <= 0}
     *                    keeps {@link SiteBuilder}'s own default
     */
    public PortalServer(Path worksDir, List<Path> projectDirs, int port,
                        SemanticIndex semanticIndex, int threads) {
        this(worksDir, projectDirs, port, semanticIndex, threads, BasePath.current());
    }

    public PortalServer(Path worksDir, List<Path> projectDirs, int port,
                        SemanticIndex semanticIndex, int threads, BasePath base) {
        this(worksDir, projectDirs, port, semanticIndex, threads, base, PortalNotice.fromEnvironment());
    }

    /**
     * As above, for a server that a proxy publishes below {@code base} (see {@link BasePath}): every URL the
     * pages and redirects of this server write is prefixed with it. {@link BasePath#none()} serves at the host root.
     */
    /**
     * As above, with the file that holds the notice shown at the top of the portal page (see {@link PortalNotice}); null for none.
     */
    public PortalServer(Path worksDir, List<Path> projectDirs, int port,
                        SemanticIndex semanticIndex, int threads, BasePath base, Path noticeFile) {
        this(worksDir, projectDirs, port, semanticIndex, threads, base, noticeFile, true);
    }

    /**
     * As above. With {@code mcp} false there is no {@code /mcp} endpoint at all: the handler is not built and every request
     * for the path is answered 404. The endpoint reads and writes files and rebuilds projects without a credential, which a
     * deployment that gives the portal to other people (k8s-pups) does not want to offer; the rest of the portal is unchanged.
     */
    public PortalServer(Path worksDir, List<Path> projectDirs, int port,
                        SemanticIndex semanticIndex, int threads, BasePath base, Path noticeFile, boolean mcp) {
        this.searcherSystem = PortalNode.buildSystem(PortalNode.name(port), PortalNode.actorPort(port));
        this.chatAsk = new ChatAsk(searcherSystem, System.getenv("AI_WORKSPACE_URL"),
                System.getProperty("html-saurus.chat-ui-nodes"));
        this.searcherTree = new SearcherTree(searcherSystem);
        this.exportWorkDirectories = ExportWorkDirectoryLedger.host(searcherSystem);
        this.activity = ActivityMonitor.host(searcherSystem);
        this.searchers = searcherTree.view();
        this.batchJobs = new com.scivicslab.jobregistry.JobRegistry(searcherSystem, 60 * 60 * 1000L);
        this.mcpEnabled = mcp;
        this.base = base;
        this.noticeFile = noticeFile;
        this.worksDir = worksDir;
        this.scopesStore = SearchScopesStore.host(searcherSystem, scopesFile());
        this.port = port;
        this.threads = threads;
        this.buildGate = ProjectBuildGate.host(searcherSystem);
        this.exportBuilds = ExportBuilds.host(searcherSystem, proj -> () -> rebuildHtmlOf(proj));
        this.registry = ProjectRegistry.host(searcherSystem);
        this.derived = DerivedIndexes.host(searcherSystem);
        for (Path p : projectDirs) {
            String name = p.getFileName().toString();
            String[] i18n = Projects.readI18nConfig(p);
            String defaultLocale = (i18n.length > 0 && !i18n[0].isBlank()) ? i18n[0] : "ja";
            Project proj = new Project(name, p, p.resolve("static-html"), p.resolve("search-index"), defaultLocale);
            registry.tell(r -> r.add(proj));
            // Default index uses the project's defaultLocale analyzer
            searcherTree.put(name, new LuceneSearcher(proj.indexDir(), proj.defaultLocale()));
            registry.tell(r -> r.setLocale(name, proj.defaultLocale()));
            // Load locale-specific indexes from search-index/<locale>/
            try {
                if (Files.isDirectory(proj.indexDir())) {
                    Files.list(proj.indexDir())
                        .filter(Files::isDirectory)
                        .forEach(locDir -> {
                            String loc = locDir.getFileName().toString();
                            String key = name + ":" + loc;
                            searcherTree.put(key, new LuceneSearcher(locDir, loc));
                            registry.tell(r -> r.setLocale(key, loc));
                        });
                }
            } catch (IOException e) {
                System.err.println("Warning: could not scan locale indexes for " + name + ": " + e.getMessage());
            }
        }
        // MCP handler: in portal mode, use worksDir as root so all projects' docs/ are accessible
        // Semantic related-docs: render the in-memory neighbour index into portal URLs
        // (project-prefixed: /<project>/<page>). Empty index -> empty map -> widget shows nothing.
        Map<String, List<Map<String, String>>> initialRelated = semanticIndex == null ? Map.of()
                : semanticIndex.servedMap((projectName, path) -> "/" + projectName + path);
        derived.tell(x -> x.installSemantic(semanticIndex, initialRelated));
        this.embed = new EmbeddingClient(System.getenv("EMBEDDING_SERVER_URL"));
        this.translate = new TranslationClient(System.getenv("TRANSLATION_SERVER_URL"),
                TranslationEndpointState.host(searcherSystem));
        this.translateCall = searcherSystem.actorOf("translate-call", new TranslateCall(translate::translate));
        this.chatCall = searcherSystem.actorOf("join-chat-call", new ChatCall(translate::chat));
        this.revision = new RevisionService(worksDir, translate::chatForRevision);
        this.translationCache = TranslationCache.load(worksDir);
        // Asked through the same broker queue (or translation server) the page translation uses, and
        // remembered next to the translations (PageTranslationBlocks_261115_oo01).
        this.joinCache = TranslationCache.load(worksDir, ParagraphJoinJudge.CACHE_FILE);
        this.joinJudge = new ParagraphJoinJudge(
                joinCache, joinAsker(),
                line -> java.util.logging.Logger.getLogger(ParagraphJoinJudge.class.getName()).info(line));
        System.out.println("Semantic related-docs: " + initialRelated.size() + " entries (in-memory)");

        java.util.function.BiFunction<String, String, List<Map<String, String>>> textRelatedResolver = (text, locale) -> {
            try {
                if (locale != null && !locale.isBlank() && searchers.containsKey(locale)) {
                    return moreLikeThisAcrossProjects(text, locale, "");
                }
                return moreLikeThisAllLocales(text, "");
            } catch (Exception e) {
                System.err.println("find-related-documents error: " + e.getMessage());
                return List.of();
            }
        };
        java.util.function.Function<String, List<Map<String, String>>> semanticQueryResolver = this::semanticSearch;
        java.util.function.Function<String, List<Map<String, String>>> semanticRelatedResolver =
            p -> semanticRelated().getOrDefault(p, List.of());
        java.util.function.Function<String, List<Map<String, String>>> siblingsResolver = ref -> {
            Map<String, String> self = resolveDocRef(ref);
            return self == null ? List.of() : directorySiblings(self.getOrDefault("srcPath", ""));
        };
        java.util.function.Function<String, List<Map<String, String>>> prerequisiteOfResolver = ref -> {
            Map<String, String> self = resolveDocRef(ref);
            return self == null ? List.of()
                : prerequisiteOfIndexNow().getOrDefault(self.getOrDefault("id", ""), List.of());
        };
        McpHandler.StageBuilder stageBuilder = (project, stage) -> {
            Project proj = project(project);
            if (proj == null) return null;
            long start = System.currentTimeMillis();
            runBuildStage(proj, stage, null);
            return System.currentTimeMillis() - start;
        };
        java.util.concurrent.Callable<Integer> reindexAllRunner = this::reindexAllCore;
        java.util.concurrent.Callable<int[]> scanWorksDirRunner = this::scanWorksDirCore;
        // No job: an MCP caller waits for the answer, so there is nobody polling for progress.
        java.util.concurrent.Callable<Integer> updateAllProjectsRunner = () -> updateAllProjectsCore(null)[0];
        java.util.function.Function<String, List<String>> navbarLabelsResolver = name -> {
            Project proj = project(name);
            return proj == null ? null : readNavbarLabels(proj.projectDir());
        };
        if (mcpEnabled) this.mcpHandler = new McpHandler(worksDir, this::defaultSearcher, searchers, this::resolveDocRef,
            textRelatedResolver, semanticQueryResolver, semanticRelatedResolver,
            siblingsResolver, prerequisiteOfResolver, stageBuilder, reindexAllRunner, scanWorksDirRunner,
            updateAllProjectsRunner, navbarLabelsResolver, this::translateCore, McpSessions.host(searcherSystem));
    }

    /**
     * Marks the backward index stale, so the next request for the backward direction builds it from
     * the sources as they are now.
     *
     * <p>Called instead of building on the spot, for the same reason startup does not build: the
     * build reads every {@code .md} file of every project, and someone who pressed Update on one
     * project should not wait for that walk. The walk happens when the answer is actually wanted.
     */
    private void invalidatePrerequisiteOfIndex() {
        derived.tell(DerivedIndexes::invalidatePrerequisiteOf);
    }

    private Map<String, List<Map<String, String>>> semanticRelated() {
        return derived.ask(DerivedIndexes::semanticRelated).join();
    }

    /** The projects, in list order, as a copy the caller owns. */
    private List<Project> projects() {
        return registry.ask(ProjectRegistry::snapshot).join();
    }

    private Project project(String name) {
        return registry.ask(r -> r.project(name)).join();
    }

    /** The locale of each searcher key, as a copy the caller owns. */
    private Map<String, String> searcherLocales() {
        return registry.ask(ProjectRegistry::searcherLocales).join();
    }

    /**
     * The backward index, built now if nothing has built it yet.
     *
     * <p>Two requests arriving together can both find it absent and both build it. That is allowed:
     * the build reads only files and ends by replacing the field with a complete map, so the second
     * result is the same as the first. Holding a lock instead would make one request wait for a
     * walk of every document, which is the cost this defers in the first place.
     *
     * @return the index, or an empty map when the walk failed
     */
    private Map<String, List<Map<String, String>>> prerequisiteOfIndexNow() {
        Map<String, List<Map<String, String>>> current = derived.ask(DerivedIndexes::prerequisiteOf).join();
        if (current != null) {
            return current;
        }
        long generation = derived.ask(DerivedIndexes::prerequisiteOfGeneration).join();
        try {
            Map<String, List<Map<String, String>>> built = buildPrerequisiteOfIndex();
            // Refused when an invalidation came in during the walk; this request still gets what it built.
            derived.ask(x -> x.installPrerequisiteOf(built, generation)).join();
            return built;
        } catch (Exception e) {
            System.err.println("Warning: could not build prerequisite-of index: " + e.getMessage());
            return Map.of();
        }
    }

    /**
     * Builds the backward index by walking every project's {@code docs/} tree and
     * reading each document's {@code ## 参考文献} section via {@link PrerequisiteSection#extractRefs}.
     * Swaps the whole map atomically at the end — never a partial update — so concurrent readers
     * never see a half-built index. See {@code PrerequisiteOf_260806_oo01}
     * (doc_SCIVICS002/html-saurus/040_design).
     */
    private Map<String, List<Map<String, String>>> buildPrerequisiteOfIndex() {
        long walkStart = System.currentTimeMillis();
        Map<String, List<Map<String, String>>> next = new LinkedHashMap<>();
        for (Project p : projects()) {
            Path projectDocsDir = p.projectDir().resolve("docs");
            if (!Files.isDirectory(projectDocsDir)) continue;
            List<Path> mdFiles;
            try (var walk = Files.walk(projectDocsDir)) {
                mdFiles = walk.filter(f -> f.toString().endsWith(".md"))
                    .filter(f -> !HiddenPaths.isHiddenUnder(projectDocsDir, f))
                    .collect(Collectors.toList());
            } catch (IOException e) {
                System.err.println("prerequisite-of index: could not walk " + projectDocsDir
                    + ": " + e.getMessage());
                continue;
            }
            for (Path md : mdFiles) {
                String id = frontmatterId(md);
                if (id == null || id.isBlank()) continue;
                String content;
                try {
                    content = Files.readString(md, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    continue;
                }
                List<PrerequisiteSection.Ref> refs;
                try {
                    refs = PrerequisiteSection.extractRefs(content);
                } catch (PrerequisiteSection.MalformedPrerequisitesException e) {
                    System.err.println("prerequisite-of index: skipping malformed ## 参考文献 in "
                        + md + ": " + e.getMessage());
                    continue;
                }
                if (refs.isEmpty()) continue;
                Map<String, String> selfHit = resolveDocRef(id);
                if (selfHit == null) continue;
                for (PrerequisiteSection.Ref ref : refs) {
                    // The kind travels with the edge, unchanged, in both directions: the name the
                    // author wrote is what is reported whichever end the caller asks from
                    // (RelationKind_260830_oo01 "逆方向の呼び名は作らない"). The hit is copied per
                    // edge because one document can be reached by several edges of different kinds.
                    Map<String, String> hit = new LinkedHashMap<>(selfHit);
                    hit.put("relation", ref.relation());
                    next.computeIfAbsent(ref.docId(), k -> new ArrayList<>()).add(hit);
                }
            }
        }
        System.out.println("prerequisite-of index: " + next.size() + " document(s) referenced, "
            + (System.currentTimeMillis() - walkStart) + "ms");
        return next;
    }

    /**
     * Creates and starts the portal HTTP server with a cached thread pool executor.
     *
     * @return the running {@link HttpServer} instance
     * @throws IOException if the server socket cannot be opened
     */
    public HttpServer start() throws IOException {
        // A directory an earlier portal left behind has a PDF or a Chrome profile nobody will delete.
        PdfExportJob.deleteStaleWorkDirectories(Path.of(System.getProperty("java.io.tmpdir")), java.time.Duration.ofDays(1));
        var server = HttpServer.create(new InetSocketAddress("0.0.0.0", port), 0);
        server.createContext("/", this::handleAll);
        // One actor per request, on its virtual thread: a handler waits on actors and sockets, and none of it should hold a real thread.
        server.setExecutor(new RequestActors(searcherSystem));
        server.start();
        // The registry forgets a job an hour after it ended; its PDF is deleted with it.
        ExportWorkDirectoryLedger.sweepEvery(exportWorkDirectories, this::registryStillKnows,
                10, java.util.concurrent.TimeUnit.MINUTES);
        if (openNode()) WorkspaceAnnouncer.start(searcherSystem, System.getenv(WorkspaceAnnouncer.ENV), port);
        // No shutdown hook: a hook is a thread of our own, and everything it closed is memory that ends with the process.
        System.out.println("Portal at http://localhost:" + server.getAddress().getPort());
        System.out.println("Press Ctrl+C to stop.");
        return server;
    }

    /**
     * Refreshes the works directory in the background from now on ({@link RefreshSchedule}).
     *
     * @param interval  the time from the end of one refresh to the start of the next
     * @param vectorsAt the time of day at which the embedding vectors are refreshed
     */
    void refreshPeriodically(java.time.Duration interval, java.time.LocalTime vectorsAt) throws IOException {
        RefreshSchedule.start(searcherSystem, worksDir, interval, vectorsAt, kind -> {
            // The full-text searchers see a new index by themselves.
            if (kind == RefreshState.Kind.VECTORS) reloadSemanticIndex();
            else invalidatePrerequisiteOfIndex();
        });
    }

    // ---- Routing ------------------------------------------------

    /**
     * Central request router. Dispatches incoming requests to the appropriate handler based on
     * the URL path: portal index, build API, global search API/page, or per-project routes.
     */
    private void handleAll(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();

        if (path.equals("/") || path.isEmpty()) {
            servePortalIndex(ex);
            return;
        }

        // The pages also declare the icon inline as a data: URL, but a browser that cannot use
        // that declaration falls back to asking the origin for /favicon.ico, and a 404 there is
        // what leaves the tab with no icon at all.
        if (path.equals("/favicon.ico")) {
            serveFavicon(ex);
            return;
        }

        // MCP endpoint for LLM tool access (development mode only — exposes unauthenticated
        // file read/write/rebuild tools. They are why this server has a jar of its own: the one
        // that serves the public site does not contain them.
        // per ProductionModeSpec_260806_oo01, doc_SCIVICS002, 010_concepts)
        if (path.equals("/mcp")) {
            if (!mcpEnabled) {
                respond(ex, 404, "text/plain", "Not Found");
                return;
            }
            mcpHandler.handle(ex);
            return;
        }

        // Scan works dir API: POST /api/scan-works-dir (development mode only)
        if (path.equals("/api/scan-works-dir")) {
            handleScanWorksDir(ex);
            return;
        }

        // Reindex all API: POST /api/reindex-all (development mode only)
        if (path.equals("/api/reindex-all")) {
            handleReindexAll(ex);
            return;
        }

        // Update all projects API (development mode only): POST /api/update-all-projects-async
        //   Rescan, HTML, index and embedding for every project, started in the background and
        //   polled through GET /api/build-status?jobId=... This is what the portal's single
        //   "Update All Projects" button calls; /api/scan-works-dir and /api/reindex-all above
        //   remain for callers that want one stage on its own.
        if (path.equals("/api/update-all-projects-async")) {
            handleUpdateAllProjectsAsync(ex);
            return;
        }

        // Per-stage build APIs (development mode only): each runs ONE stage for the named project.
        //   POST /api/build-html/<project>      — static HTML only, of the documents that changed
        //   POST /api/build-html-full/<project> — static HTML only, every page
        //   POST /api/build-index/<project>     — Lucene full-text index only
        //   POST /api/build-embedding/<project> — embedding (RAG) vectors only
        //   POST /api/build-all/<project>       — HTML, index, and embedding in sequence
        if (path.startsWith("/api/build-html/")) {
            handleBuildStage(ex, path.substring("/api/build-html/".length()), "html");
            return;
        }
        if (path.startsWith("/api/build-html-full/")) {
            handleBuildStage(ex, path.substring("/api/build-html-full/".length()), "html-full");
            return;
        }
        if (path.startsWith("/api/build-index/")) {
            handleBuildStage(ex, path.substring("/api/build-index/".length()), "index");
            return;
        }
        if (path.startsWith("/api/build-embedding/")) {
            handleBuildStage(ex, path.substring("/api/build-embedding/".length()), "embedding");
            return;
        }
        if (path.startsWith("/api/build-all/")) {
            handleBuildStage(ex, path.substring("/api/build-all/".length()), "all");
            return;
        }

        // Background build (development mode only): POST /api/build-async/<stage>/<project> starts
        // the build and answers at once with a job id; GET /api/build-status?jobId=... reports it.
        // The synchronous /api/build-<stage>/<project> above stays for the MCP build-* tools.
        if (path.startsWith("/api/build-async/")) {
            handleBuildAsync(ex, path.substring("/api/build-async/".length()));
            return;
        }
        if (path.equals("/api/build-status")) {
            handleBuildStatus(ex);
            return;
        }

        // Navbar labels refresh (development mode only): GET /api/navbar-labels/<project>
        //   Re-reads docusaurus.config.ts live and returns the current position:'left' labels,
        //   so a portal row can refresh its label list in place without a full page reload.
        if (path.startsWith("/api/navbar-labels/")) {
            handleNavbarLabels(ex, path.substring("/api/navbar-labels/".length()));
            return;
        }



        // Search scopes (JSON): GET lists them, POST {"name","query"} adds one, DELETE ?id= removes one.
        if (path.equals("/api/search-scopes")) {
            handleSearchScopes(ex);
            return;
        }

        // Cross-project search API (JSON): GET /api/search?q=... (development mode only — the
        // the human-facing equivalent is the SSR /search page below)
        if (path.equals("/api/search")) {
            handleGlobalSearch(ex);
            return;
        }

        // Broken same-site links of one project's built pages (JSON): GET /api/link-check?project=...
        if (path.equals("/api/link-check")) {
            handleLinkCheck(ex);
            return;
        }

        // Related documents API (JSON): GET /api/related?path=... (development mode only)
        if (path.equals("/api/related")) {
            handleRelated(ex);
            return;
        }

        // Semantic (embedding-based) related documents API (JSON): GET /api/related-semantic?path=...
        if (path.equals("/api/related-semantic")) {
            handleRelatedSemantic(ex);
            return;
        }

        // Semantic query search API (JSON): GET /api/search-semantic?q=... (development mode only)
        if (path.equals("/api/search-semantic")) {
            handleSearchSemantic(ex);
            return;
        }

        // Text similarity API: POST /api/find-related
        if (path.equals("/api/find-related")) {
            handleFindRelated(ex);
            return;
        }

        // Page translation: start one Batch Job for all the blocks of a page, then look the
        // finished ones up in the cache as they appear. Body: {"label":"...","blocks":[{"text","lang"}...]}.
        if (path.equals("/api/translate-page")) {
            handleTranslatePage(ex);
            return;
        }
        if (path.equals("/api/translate-lookup")) {
            handleTranslateLookup(ex);
            return;
        }
        // Which candidate pairs of paragraphs are one sentence cut in two: {"pairs":[{"a","b"}...]}.
        if (path.equals("/api/join-check")) {
            handleJoinCheck(ex);
            return;
        }

        // On-demand paragraph translation API: POST /api/translate?lang=...
        if (path.equals("/api/translate")) {
            handleTranslate(ex);
            return;
        }

        // Import tab: start a PDF OCR import as a background job. Form
        // fields: path, project, destPath, backend, pagesPerFile, title (optional). The job runs
        // to completion server-side; the browser only polls status below.
        if (path.equals("/api/import/pdf/start")) {
            handleImportPdfStart(ex);
            return;
        }

        // Import tab: start one PDF OCR import job per PDF directly inside a directory. Form
        // fields: path (directory), project, destPath, backend, pagesPerFile.
        if (path.equals("/api/import/pdf/bulk")) {
            handleImportPdfBulk(ex);
            return;
        }

        // Import tab: start a video transcript import as a background job.
        // Form fields: url, project, destPath, title (optional), filename (optional).
        if (path.equals("/api/import/video/start")) {
            handleImportVideoStart(ex);
            return;
        }

        // Export tab: every document under one directory of a doc project as one PDF
        // (ExportToPdf_261119_oo01). The job runs in the same JobRegistry as the imports.
        if (path.equals("/api/export/dirs")) {
            handleExportDirs(ex);
            return;
        }
        if (path.equals("/api/export/pdf/start")) {
            handleExportStart(ex);
            return;
        }
        if (path.equals("/api/export/download")) {
            handleExportDownload(ex);
            return;
        }

        // Import tab: the job endpoints below serve every import kind, not only PDF -- one
        // JobRegistry holds them all, so the Batch Job list is one list.
        if (path.equals("/api/import/status")) {
            handleImportStatus(ex);
            return;
        }
        if (path.equals("/api/import/jobs")) {
            handleImportJobs(ex);
            return;
        }
        if (path.equals("/api/import/clear")) {
            handleImportClear(ex);
            return;
        }
        // Requests an in-progress import stop before its next step.
        if (path.equals("/api/import/stop")) {
            handleImportStop(ex);
            return;
        }

        // Import tab: import a Word (.docx) file, no OCR. Multipart: file,
        // project, destPath, title (optional).
        if (path.equals("/api/import/word")) {
            handleImportWord(ex);
            return;
        }

        // Import tab: import a plain text file, no OCR. Form fields: path, project,
        // destPath, title (optional).
        if (path.equals("/api/import/text")) {
            handleImportText(ex);
            return;
        }

        // Import tab: import a web page, no OCR. Form fields: url, project,
        // destPath, title (optional), filename (optional).
        if (path.equals("/api/import/web")) {
            handleImportWeb(ex);
            return;
        }

        // Resolve a document id (or path fragment) to its canonical served URL (JSON): GET
        // /api/resolve?id=... (development mode only)
        if (path.equals("/api/resolve")) {
            handleResolve(ex);
            return;
        }

        // The Revise panel (development mode only): /api/revise/<action> (RevisionPanel_261120_oo01).
        if (path.startsWith("/api/revise/")) {
            handleRevise(ex, path.substring("/api/revise/".length()));
            return;
        }

        // One representation of a document (text/plain): GET /api/source?path=...&format=... (development
        // mode only). The copy bar opens this in a new tab for each of the three full-text formats.
        if (path.equals("/api/source")) {
            handleSource(ex);
            return;
        }

        // Table-of-contents proximity: docs in the same grouping directory (JSON): GET
        // /api/siblings?id=... (development mode only)
        if (path.equals("/api/siblings")) {
            handleSiblings(ex);
            return;
        }

        // What this server is showing (JSON): GET /api/activity. It reports what the author is
        // reading on their own machine, which is why only this server has it.
        if (path.equals("/api/activity")) {
            handleActivity(ex);
            return;
        }

        // Prerequisite documents (JSON): GET /api/prerequisites?id=... — the "## 参考文献" section
        if (path.equals("/api/prerequisites")) {
            handlePrerequisites(ex);
            return;
        }

        // Reverse of prerequisites (JSON): GET /api/prerequisite-of?id=... — documents that name
        // this one as a prerequisite in their own "## 参考文献" section
        if (path.equals("/api/prerequisite-of")) {
            handlePrerequisiteOf(ex);
            return;
        }

        // Cross-project search page (SSR): GET /search?q=... — the same thing the public site
        // offers its readers, across every project instead of one
        if (path.equals("/search")) {
            handleSearchPage(ex);
            return;
        }

        // Related documents page (SSR): GET /related?path=... (development mode only)
        if (path.equals("/related")) {
            handleRelatedPage(ex);
            return;
        }

        // Semantic related documents page (SSR): GET /related-semantic?path=... (development mode only)
        if (path.equals("/related-semantic")) {
            handleRelatedSemanticPage(ex);
            return;
        }

        // Semantic query search page (SSR): GET /search-semantic?q=... (development mode only)
        if (path.equals("/search-semantic")) {
            handleSearchSemanticPage(ex);
            return;
        }

        // Find-related page (SSR): POST /find-related
        if (path.equals("/find-related")) {
            handleFindRelatedPage(ex);
            return;
        }

        // Split: /<project>[/<rest>]
        String stripped = path.startsWith("/") ? path.substring(1) : path;
        int slash = stripped.indexOf('/');
        String projectName = slash >= 0 ? stripped.substring(0, slash) : stripped;
        String rest = slash >= 0 ? stripped.substring(slash) : "/";

        Project proj = project(projectName);
        if (proj == null) {
            respond(ex, 404, "text/plain", "Project not found: " + projectName);
            return;
        }

        // Redirect /<project> → /<project>/
        if (slash < 0) {
            ex.getResponseHeaders().set("Location", base.url("/" + projectName + "/"));
            ex.sendResponseHeaders(302, -1);
            return;
        }

        if (rest.equals("/") || rest.isEmpty()) rest = "/index.html";

        if (rest.startsWith("/search")) {
            handleSearch(ex, proj);
        } else {
            handleStatic(ex, proj, rest);
        }
    }

    // ---- Scan works dir API endpoint -----------------------------

    /**
     * Handles {@code POST /api/scan-works-dir} requests. Rescans the works directory, builds and
     * indexes each project subdirectory not yet known to this server, and drops the projects whose
     * directory the rescan no longer finds. Projects that are still there are left untouched.
     */
    private void handleScanWorksDir(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        long start = System.currentTimeMillis();
        try {
            int[] result = scanWorksDirCore();
            long elapsed = System.currentTimeMillis() - start;
            respond(ex, 200, "application/json",
                "{\"status\":\"ok\",\"total\":" + result[0] + ",\"added\":" + result[1]
                    + ",\"removed\":" + result[2] + ",\"ms\":" + elapsed + "}");
        } catch (Exception e) {
            System.err.println("Scan works dir error: " + e.getMessage());
            respond(ex, 500, "application/json",
                "{\"status\":\"failed\",\"error\":\"Scan failed\",\"message\":" + jsonStr(String.valueOf(e.getMessage())) + "}");
        }
    }

    /**
     * Makes the registry match the works directory: builds and indexes each project subdirectory
     * not yet known to this server, and drops each registered project the rescan no longer finds.
     * Projects that are still there are left untouched. Returns
     * {@code {total known projects, newly added, removed}}. Shared by {@link #handleScanWorksDir}
     * (REST) and the MCP {@code scan-works-dir} tool.
     */
    private int[] scanWorksDirCore() throws IOException {
        // A key no project name can be: a name is a directory name and holds no NUL.
        var turn = new ProjectBuildGate.Turn(buildGate, "\0scan-works-dir");
        try {
            return turn.run(this::scanWorksDirTurn);
        } catch (IOException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("scan of the works directory failed", e);
        }
    }

    private int[] scanWorksDirTurn() throws IOException {
        System.out.println("Scan works dir requested: rescanning " + worksDir);
        List<Path> found = Projects.findProjects(worksDir);
        int added = 0;
        List<String> failed = new ArrayList<>();
        for (Path p : found) {
            String name = p.getFileName().toString();
            if (project(name) == null) {
                if (!BuildStages.build(p.resolve("docs"), p.resolve("static-html"), false, threads)) {
                    // Registering a project that has no pages would list a row whose every link is a 404;
                    // the next scan finds it unknown again and tries again.
                    System.err.println("  Not added (HTML build failed): " + name);
                    failed.add(name);
                    continue;
                }
                BuildStages.reindex(p.resolve("docs"), p.resolve("search-index"));
                String[] i18n = Projects.readI18nConfig(p);
                String defaultLocale = (i18n.length > 0 && !i18n[0].isBlank()) ? i18n[0] : "ja";
                Project proj = new Project(name, p, p.resolve("static-html"), p.resolve("search-index"), defaultLocale);
                registry.tell(r -> r.add(proj));
                searcherTree.put(name, new LuceneSearcher(proj.indexDir(), defaultLocale));
                registry.tell(r -> r.setLocale(name, defaultLocale));
                System.out.println("  Added: " + name);
                added++;
            }
        }
        int removed = removeVanishedProjects(
                found.stream().map(p -> p.getFileName().toString()).collect(java.util.stream.Collectors.toSet()));
        if (added > 0 || removed > 0) {
            // Same order a fresh start gives: Projects.findProjects sorts, and the portal draws the
            // list in list order. Appending would leave a project found by a scan at the bottom
            // until the next restart moved it to where its name says it belongs.
            registry.tell(ProjectRegistry::sortByName);
            invalidatePrerequisiteOfIndex();
        }
        if (!failed.isEmpty()) {
            throw new IOException("HTML build failed for new project(s), not added: " + String.join(", ", failed));
        }
        return new int[]{projects().size(), added, removed};
    }

    /**
     * Drops every registered project whose name {@link Main#findProjects} no longer returns —
     * the directory was renamed or deleted, or it lost the {@code docs/} directory or the
     * Docusaurus config that make a directory a project.
     *
     * <p>Without this, a renamed project leaves a row in the portal whose every link answers 404,
     * search goes on offering its documents at addresses that no longer exist, and the
     * whole-portal update goes on rebuilding a path that is not there — recreating its
     * {@code search-index/} directory on the way, because {@link Main#reindexAll} creates that
     * directory before it indexes into it.</p>
     *
     * <p>Each removed project's searchers are closed before their actors are stopped, so that the
     * Lucene reader and the directory handles are released rather than held until the process
     * exits. A project has one searcher under its own name and one per locale sub-index under
     * {@code <project>:<locale>}, and all of them go.</p>
     *
     * <p>A project that this scan cannot see for a transient reason (an unreadable mount, say) is
     * removed too, and comes back on the next scan that can see it. Removal only changes what this
     * server has registered; nothing on disk is touched.</p>
     *
     * @param foundNames the project names this scan found on disk
     * @return the number of projects removed
     */
    private int removeVanishedProjects(java.util.Set<String> foundNames) {
        List<Project> vanished = registry.ask(r -> r.removeNotIn(foundNames)).join();
        for (Project proj : vanished) {
            String localePrefix = proj.name() + ":";
            List<String> keys = searchers.keySet().stream()
                    .filter(key -> key.equals(proj.name()) || key.startsWith(localePrefix))
                    .toList();
            for (String key : keys) {
                searcherTree.close(key);
            }
            System.out.println("  Removed: " + proj.name());
        }
        return vanished.size();
    }

    // ---- Reindex All API endpoint -------------------------------

    /** Handles {@code POST /api/reindex-all}. Re-runs the search indexer for every project. */
    private void handleReindexAll(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        long start = System.currentTimeMillis();
        try {
            int total = reindexAllCore();
            long elapsed = System.currentTimeMillis() - start;
            respond(ex, 200, "application/json",
                "{\"status\":\"ok\",\"total\":" + total + ",\"ms\":" + elapsed + "}");
        } catch (Exception e) {
            System.err.println("Reindex all error: " + e.getMessage());
            respond(ex, 500, "application/json", "{\"error\":\"Reindex failed\"}");
        }
    }

    /**
     * Re-runs the search indexer for every project, returning the project count. Shared by
     * {@link #handleReindexAll} (REST) and the MCP {@code reindex-all} tool.
     */
    private int reindexAllCore() throws Exception {
        System.out.println("Reindex all requested");
        for (Project p : projects()) {
            BuildStages.reindexAll(p.projectDir(), false);
            System.out.println("  Reindexed: " + p.name());
        }
        invalidatePrerequisiteOfIndex();
        return projects().size();
    }

    /**
     * Handles {@code GET /api/source?path=<siteName>/docs/<relativePath>&format=<md-om|md-latex|html|text|lisp>}
     * and returns one representation of that document as {@code text/plain}, so the browser shows the
     * markup instead of drawing it. {@code md-om} is the file on disk, whose formulas are om blocks.
     * {@code md-latex} is the same text with the formulas written as LaTeX, which is the form a reader
     * sees. {@code html} is that LaTeX form converted, without the surrounding page, and {@code text} is
     * that HTML with the tags removed. {@code lisp} is the rule file {@code <name>.lisp} beside the
     * Markdown file, the rst-on-xml source the Markdown was generated from; 404 when there is none.
     * Development mode only, and limited to {@code .md} files under the works directory.
     */
    private void handleSource(HttpExchange ex) throws IOException {
        String rel = queryParam(ex, "path");
        String format = queryParam(ex, "format");
        if (format.isBlank()) format = "md-om";
        if (rel.isBlank()) {
            respond(ex, 400, "text/plain; charset=UTF-8", "missing path");
            return;
        }
        Path file = worksDir.resolve(rel).normalize();
        boolean servable = file.startsWith(worksDir)
            && file.getFileName().toString().endsWith(".md")
            && Files.isRegularFile(file);
        if (!servable) {
            respond(ex, 404, "text/plain; charset=UTF-8", "not found");
            return;
        }
        String body;
        switch (format) {
            case "md-om" -> body = Files.readString(file, StandardCharsets.UTF_8);
            case "lisp" -> {
                Path lisp = file.resolveSibling(file.getFileName().toString().replaceFirst("\\.md$", ".lisp"));
                if (!Files.isRegularFile(lisp)) {
                    respond(ex, 404, "text/plain; charset=UTF-8", "not found");
                    return;
                }
                body = Files.readString(lisp, StandardCharsets.UTF_8);
            }
            case "md-latex" -> body = FormulaSource.readAsLatex(file);
            case "html", "text" -> {
                MarkdownConverter converter = new MarkdownConverter();
                String html = converter.convertMarkdown(
                        converter.parseFrontmatter(FormulaSource.readAsLatex(file))[1]);
                body = format.equals("text") ? htmlToPlainText(html) : html;
            }
            default -> {
                respond(ex, 400, "text/plain; charset=UTF-8", "unknown format: " + format);
                return;
            }
        }
        respond(ex, 200, "text/plain; charset=UTF-8", body);
    }

    /**
     * Handles the Revise panel's requests ({@code RevisionPanel_261120_oo01}). {@code GET antipatterns} lists the
     * antipattern collection; the rest are {@code POST} with a JSON body:
     * {@code locate} {path,start,end}, {@code proposals} {path,fromLine,toLine,hash,kind,value},
     * {@code apply-proposals} {original,proposals}, {@code write} {path,fromLine,toLine,hash,revised} and
     * {@code log} (one revision's record). A failed LLM call answers 502 with the reason.
     */
    private void handleRevise(HttpExchange ex, String action) throws IOException {
        com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();
        try {
            if (action.equals("antipatterns")) {
                respond(ex, 200, "application/json", json.writeValueAsString(revision.antipatterns()));
                return;
            }
            if (action.equals("chat-nodes")) {
                respond(ex, 200, "application/json", json.writeValueAsString(chatAsk.chatNodes()));
                return;
            }
            if (action.equals("ask-chat") && "GET".equalsIgnoreCase(ex.getRequestMethod())) {
                ChatAsk.Answer a = chatAsk.answer(queryParam(ex, "id"));
                if (a == null) {
                    respond(ex, 404, "application/json", revisionError(json, "no such request"));
                } else if (!a.answered()) {
                    respond(ex, 200, "application/json", "{\"answered\":false}");
                } else {
                    respond(ex, 200, "application/json", json.writeValueAsString(json.createObjectNode()
                            .put("answered", true).put("text", a.text())
                            .set("proposals", RevisionService.toJson(revision.proposalsFromReply(
                                    a.reply() == null ? a.text() : a.reply())))));
                }
                return;
            }
            if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                respond(ex, 405, "text/plain", "Method Not Allowed");
                return;
            }
            com.fasterxml.jackson.databind.JsonNode in = json.readTree(ex.getRequestBody());
            switch (action) {
                case "locate" -> {
                    RevisionService.Located l = revision.locate(in.path("path").asText(""),
                            in.path("start").asText(""), in.path("end").asText(""));
                    if (l == null) {
                        respond(ex, 404, "application/json", revisionError(json,
                                "the selected part was not found in the Markdown file"));
                    } else {
                        respond(ex, 200, "application/json", json.writeValueAsString(l));
                    }
                }
                case "proposals" -> {
                    String original = revision.linesIfUnchanged(in.path("path").asText(""),
                            in.path("fromLine").asInt(), in.path("toLine").asInt(), in.path("hash").asText(""));
                    if (original == null) {
                        respond(ex, 409, "application/json", revisionError(json,
                                "the file changed after the part was taken in; take it in again"));
                        return;
                    }
                    String rule = revision.instruction(in.path("kind").asText(""), in.path("value").asText(""));
                    List<RevisionService.Proposal> proposals = revision.proposals(original, rule);
                    respond(ex, 200, "application/json", json.writeValueAsString(
                            json.createObjectNode().set("proposals", RevisionService.toJson(proposals))));
                }
                case "ask-chat" -> {
                    String path = in.path("path").asText("");
                    int from = in.path("fromLine").asInt(), to = in.path("toLine").asInt();
                    String original = revision.linesIfUnchanged(path, from, to, in.path("hash").asText(""));
                    if (original == null) {
                        respond(ex, 409, "application/json", revisionError(json,
                                "the file changed after the part was taken in; take it in again"));
                        return;
                    }
                    String rule = revision.instruction(in.path("kind").asText(""), in.path("value").asText(""));
                    String id = chatAsk.ask(in.path("node").asText(""), in.path("chat").asText(""),
                            RevisionService.conversationPrompt(path, from, to, original, rule));
                    respond(ex, 200, "application/json", json.writeValueAsString(
                            json.createObjectNode().put("requestId", id)));
                }
                case "apply-proposals" -> {
                    String revised = revision.applyProposals(in.path("original").asText(""),
                            RevisionService.fromJson(in.path("proposals")));
                    respond(ex, 200, "application/json", json.writeValueAsString(
                            json.createObjectNode().put("revised", revised)));
                }
                case "write" -> {
                    String rel = in.path("path").asText("");
                    RevisionService.WriteResult r = revision.writeBack(rel, in.path("fromLine").asInt(),
                            in.path("toLine").asInt(), in.path("hash").asText(""), in.path("revised").asText(""));
                    if (!r.written()) {
                        respond(ex, 409, "application/json", revisionError(json, r.reason()));
                        return;
                    }
                    Project proj = project(rel.contains("/") ? rel.substring(0, rel.indexOf('/')) : rel);
                    String rebuilt = "no project";
                    if (proj != null) {
                        try {
                            runBuildStage(proj, "html", null);
                            rebuilt = "html";
                        } catch (Exception e) {
                            rebuilt = "failed: " + e.getMessage();
                        }
                    }
                    respond(ex, 200, "application/json", json.writeValueAsString(json.createObjectNode()
                            .put("written", true).put("hash", r.hash()).put("rebuilt", rebuilt)));
                }
                case "log" -> {
                    revision.log(in);
                    respond(ex, 200, "application/json", "{}");
                }
                default -> respond(ex, 404, "application/json", revisionError(json, "unknown action " + action));
            }
        } catch (IllegalArgumentException e) {
            respond(ex, 400, "application/json", revisionError(json, e.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            respond(ex, 502, "application/json", revisionError(json, "the LLM call was interrupted"));
        } catch (IOException e) {
            respond(ex, 502, "application/json", revisionError(json, e.getMessage()));
        }
    }

    private static String revisionError(com.fasterxml.jackson.databind.ObjectMapper json, String message)
            throws IOException {
        return json.writeValueAsString(json.createObjectNode().put("error", message == null ? "error" : message));
    }

    /**
     * The visible text of converted HTML, for pasting where Markdown is not read, an email being the
     * case this exists for. The end of a block becomes a newline and table cells are separated by a tab,
     * so a table keeps its reading order; the rest is removing the tags and then unescaping the entities
     * the converter writes. {@code &amp;amp;} is unescaped last, so that an escaped entity in the source
     * does not turn into the character it names.
     */
    private static String htmlToPlainText(String html) {
        String text = html
            .replaceAll("(?is)<br\\s*/?>", "\n")
            .replaceAll("(?is)</(p|h[1-6]|li|pre|blockquote|div|tr)>", "\n")
            .replaceAll("(?is)</(td|th)>", "\t")
            .replaceAll("(?is)<[^>]+>", "");
        text = text.replace("&nbsp;", " ")
                   .replace("&lt;", "<")
                   .replace("&gt;", ">")
                   .replace("&quot;", "\"")
                   .replace("&#39;", "'")
                   .replace("&amp;", "&");
        return text.replaceAll("\t+\n", "\n").replaceAll("\n{3,}", "\n\n").strip() + "\n";
    }

    /**
     * Handles {@code GET /api/resolve?id=<docId>} (alias {@code ?ref=<idOrPathFragment>}). Returns the
     * canonical served URL for a document as JSON {@code {id,title,path,srcPath}}, or HTTP 404 when the
     * reference resolves to no document. Deterministic id&rarr;URL: prefers an exact document-id match,
     * so callers do not have to scrape full-text search results.
     */
    private void handleResolve(HttpExchange ex) throws IOException {
        String ref = queryParam(ex, "id");
        if (ref.isBlank()) ref = queryParam(ex, "ref");
        if (ref.isBlank()) {
            respond(ex, 400, "application/json", "{\"error\":\"missing id\"}");
            return;
        }
        Map<String, String> m = resolveDocRef(ref);
        if (m == null) {
            respond(ex, 404, "application/json", "{\"error\":\"not found\",\"id\":" + jsonStr(ref) + "}");
            return;
        }
        String json = "{"
            + "\"id\":" + jsonStr(m.getOrDefault("id", "")) + ","
            + "\"title\":" + jsonStr(m.getOrDefault("title", "")) + ","
            + "\"path\":" + jsonStr(m.getOrDefault("path", "")) + ","
            + "\"srcPath\":" + jsonStr(m.getOrDefault("srcPath", ""))
            + "}";
        respond(ex, 200, "application/json; charset=UTF-8", json);
    }

    /**
     * Handles {@code GET /api/siblings?id=<docId>} (alias {@code ?ref=...}). Returns the documents that
     * live in the same grouping directory as the referenced document — "table of contents" proximity —
     * as a JSON array of {@code {id,title,path,srcPath,summary}}. With the one-document-per-subdirectory
     * layout, the grouping directory is the parent of the document's own subdirectory, and siblings are
     * the documents under the other subdirectories directly within it (it does NOT cross into a different
     * grouping subdirectory). For a flat directory holding several {@code .md} files, siblings are the
     * other {@code .md} files in that same directory.
     */
    private void handleSiblings(HttpExchange ex) throws IOException {
        String ref = queryParam(ex, "id");
        if (ref.isBlank()) ref = queryParam(ex, "ref");
        if (ref.isBlank()) {
            respond(ex, 400, "application/json", "{\"error\":\"missing id\"}");
            return;
        }
        Map<String, String> self = resolveDocRef(ref);
        if (self == null) {
            respond(ex, 404, "application/json", "{\"error\":\"not found\",\"id\":" + jsonStr(ref) + "}");
            return;
        }
        RelatedDocsView.writeJson(ex, directorySiblings(self.getOrDefault("srcPath", "")));
    }

    /** Collects the sibling documents (same grouping directory) for a source {@code .md} path. */
    private List<Map<String, String>> directorySiblings(String srcPath) {
        List<Map<String, String>> out = new ArrayList<>();
        if (srcPath == null || srcPath.isBlank()) return out;
        try {
            Path mdFile = Path.of(srcPath).toAbsolutePath().normalize();
            Path docDir = mdFile.getParent();
            if (docDir == null) return out;
            boolean nested = countMarkdown(docDir) <= 1;          // one-doc-per-subdirectory layout
            Path groupDir = nested ? docDir.getParent() : docDir;
            if (groupDir == null) return out;

            // Gather candidate .md files within the grouping directory only (one subdir level for the
            // nested layout), never descending into a sibling grouping subdirectory.
            List<Path> mds = new ArrayList<>();
            List<Path> children;
            try (var st = Files.list(groupDir)) {
                children = st.filter(e -> !HiddenPaths.isHidden(e)).sorted().collect(Collectors.toList());
            }
            for (Path e : children) {
                if (Files.isRegularFile(e) && e.getFileName().toString().endsWith(".md")) {
                    mds.add(e);
                } else if (nested && Files.isDirectory(e)) {
                    try (var sub = Files.list(e)) {
                        sub.filter(Files::isRegularFile)
                           .filter(f -> !HiddenPaths.isHidden(f))
                           .filter(f -> f.getFileName().toString().endsWith(".md"))
                           .sorted().forEach(mds::add);
                    }
                }
            }

            Set<String> seen = new LinkedHashSet<>();
            for (Path md : mds) {
                if (md.toAbsolutePath().normalize().equals(mdFile)) continue;
                String id = frontmatterId(md);
                Map<String, String> hit = (id != null && !id.isBlank()) ? resolveDocRef(id) : null;
                if (hit == null) continue;                        // only return docs that actually resolve
                String key = hit.getOrDefault("srcPath", md.toString());
                if (seen.add(key)) out.add(hit);
                if (out.size() >= 20) break;
            }
        } catch (Exception e) {
            System.err.println("siblings error for " + srcPath + ": " + e.getMessage());
        }
        return out;
    }

    /** Remembers one served document ({@link ActivityMonitor}); sent as a message, so a request never waits for it. */
    private void noteServed(String path, String title) {
        long now = System.currentTimeMillis();
        activity.tell(m -> m.noteServed(path, title, now));
    }

    /** @return the {@code <title>} of a built page, without the site name the builder appends */
    private static String titleOf(String html) {
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("<title>(.*?)</title>", java.util.regex.Pattern.DOTALL)
                        .matcher(html);
        if (!m.find()) return "";
        String title = m.group(1).replaceAll("\\s+", " ").strip();
        int bar = title.lastIndexOf(" | ");
        return bar > 0 ? title.substring(0, bar).strip() : title;
    }

    /** The Activity column's LLM budget ({@code ActivitySummary_260905_oo01}): at most one
     *  translation call per this interval; a miss outside the window answers with the original
     *  title instead of waiting. */
    private static final long ACTIVITY_TRANSLATE_INTERVAL_MS = 30 * 60 * 1000;

    /**
     * Handles {@code GET /api/activity}. Answers what this server is showing: the document it sent
     * most recently, and the ones before it ({@code ActivitySummary_260905_oo01}).
     *
     * <p>The one-line {@code summary} is in English — AI-workspace's Instances table shows every
     * app's answer in one language — so the most recent document's title is translated through
     * {@link #translateCore} (disk-cached; a title is translated once, ever). {@code parts} keeps
     * the titles as their authors wrote them: that list is the detail view, and a title is a
     * human's own words.</p>
     */
    private void handleActivity(HttpExchange ex) throws IOException {
        List<ActivityMonitor.Served> recent = activity.ask(ActivityMonitor::recent).join();
        String summary = recent.isEmpty()
                ? "Serving documentation; no document has been opened yet."
                : activitySummaryEnglish(recent.get(0).title());
        StringBuilder parts = new StringBuilder("[");
        for (int i = 0; i < recent.size(); i++) {
            if (i > 0) parts.append(",");
            parts.append("{\"name\":").append(jsonStr(recent.get(i).path()))
                 .append(",\"summary\":").append(jsonStr(recent.get(i).title())).append("}");
        }
        parts.append("]");
        String asOf = recent.isEmpty() ? java.time.Instant.now().toString()
                : java.time.Instant.ofEpochMilli(recent.get(0).at()).toString();
        respond(ex, 200, "application/json",
                "{\"summary\":" + jsonStr(summary) + ",\"asOf\":" + jsonStr(asOf)
                        + ",\"parts\":" + parts + "}");
    }

    /**
     * The English form of one served document's title, for the Activity column. A cached
     * translation answers for free; an uncached one costs an LLM call, allowed at most once per
     * {@link #ACTIVITY_TRANSLATE_INTERVAL_MS}. Outside that window — or when the translation
     * server is down — the original title is the answer: a stale-language line beats an empty one.
     */
    private String activitySummaryEnglish(String title) {
        String cached = translationCache.get(TranslationCache.key(title, "English"));
        if (cached != null) return cached;
        long now = System.currentTimeMillis();
        if (!activity.ask(m -> m.claimTranslation(now, ACTIVITY_TRANSLATE_INTERVAL_MS)).join()) {
            return title;
        }
        String english = translateCore(title, "English");
        return english == null || english.isBlank() ? title : english;
    }

    /**
     * Handles {@code GET /api/prerequisites?id=<docId>} (alias {@code ?ref=...}). Returns the
     * documents listed under the referenced document's {@code ## 参考文献} section — a non-symmetric
     * "read this first" relation distinct from similarity-based search, per
     * {@code PrerequisiteDocument_260728_oo01} (doc_SCIVICS002/html-saurus/040_design) — as a JSON array
     * of {@code {id,title,path,srcPath,summary}}. Returns HTTP 404 when {@code id}/{@code ref} itself
     * does not resolve; returns an empty array when the document resolves but has no
     * {@code ## 参考文献} section (absence of the section does not mean no prerequisite exists).
     */
    private void handlePrerequisites(HttpExchange ex) throws IOException {
        String ref = queryParam(ex, "id");
        if (ref.isBlank()) ref = queryParam(ex, "ref");
        if (ref.isBlank()) {
            respond(ex, 400, "application/json", "{\"error\":\"missing id\"}");
            return;
        }
        Map<String, String> self = resolveDocRef(ref);
        if (self == null) {
            respond(ex, 404, "application/json", "{\"error\":\"not found\",\"id\":" + jsonStr(ref) + "}");
            return;
        }
        RelatedDocsView.writeJson(ex, prerequisitesFor(self.getOrDefault("srcPath", "")));
    }

    /** Resolves the {@code ## 参考文献} references of a source {@code .md} file to hit maps. */
    private List<Map<String, String>> prerequisitesFor(String srcPath) {
        List<Map<String, String>> out = new ArrayList<>();
        if (srcPath == null || srcPath.isBlank()) return out;
        try {
            String content = Files.readString(Path.of(srcPath), StandardCharsets.UTF_8);
            for (PrerequisiteSection.Ref ref : PrerequisiteSection.extractRefs(content)) {
                Map<String, String> hit = resolveDocRef(ref.docId());
                if (hit != null) {
                    out.add(PrerequisiteSection.withCategory(hit, ref));
                }
            }
        } catch (IOException | PrerequisiteSection.MalformedPrerequisitesException e) {
            System.err.println("Prerequisites lookup failed for " + srcPath + ": " + e.getMessage());
        }
        return out;
    }

    /**
     * Handles {@code GET /api/prerequisite-of?id=<docId>} (alias {@code ?ref=...}). Returns the
     * documents whose own {@code ## 参考文献} section names the referenced document as a
     * prerequisite — the reverse direction of {@link #handlePrerequisites}, served from the
     * precomputed the backward index rather than read fresh per request, per
     * {@code PrerequisiteOf_260806_oo01} (doc_SCIVICS002/html-saurus/040_design). Returns HTTP 404
     * only when {@code id}/{@code ref} itself does not resolve; a document nobody references
     * returns an empty array, not 404.
     */
    private void handlePrerequisiteOf(HttpExchange ex) throws IOException {
        String ref = queryParam(ex, "id");
        if (ref.isBlank()) ref = queryParam(ex, "ref");
        if (ref.isBlank()) {
            respond(ex, 400, "application/json", "{\"error\":\"missing id\"}");
            return;
        }
        Map<String, String> self = resolveDocRef(ref);
        if (self == null) {
            respond(ex, 404, "application/json", "{\"error\":\"not found\",\"id\":" + jsonStr(ref) + "}");
            return;
        }
        List<Map<String, String>> hits = prerequisiteOfIndexNow().getOrDefault(self.getOrDefault("id", ""), List.of());
        RelatedDocsView.writeJson(ex, hits);
    }

    /** Counts {@code .md} files directly inside a directory. */
    private static int countMarkdown(Path dir) {
        try (var s = Files.list(dir)) {
            return (int) s.filter(Files::isRegularFile)
                          .filter(p -> p.getFileName().toString().endsWith(".md")).count();
        } catch (IOException e) {
            return 0;
        }
    }

    /** Reads the frontmatter {@code id:} from a Markdown file, or null if absent. */
    private static String frontmatterId(Path md) {
        try {
            String s = Files.readString(md, StandardCharsets.UTF_8);
            if (!s.startsWith("---")) return null;
            int end = s.indexOf("\n---", 3);
            if (end < 0) return null;
            for (String line : s.substring(3, end).split("\n")) {
                String t = line.strip();
                if (t.startsWith("id:")) {
                    return t.substring(3).strip().replaceAll("^['\"]|['\"]$", "");
                }
            }
        } catch (IOException e) {
            /* ignore unreadable file */
        }
        return null;
    }

    /**
     * Resolves a document reference (a document id, or a fragment of its source/served path) to an
     * enriched hit map ({@code id,title,path,srcPath,summary}) by querying the full-text index.
     * Deterministic: an exact document-id match wins, otherwise a path-fragment match; if neither
     * matches it returns {@code null} (it does NOT fall back to an unrelated top search hit, so a
     * bogus reference does not silently resolve to the wrong document).
     */
    private Map<String, String> resolveDocRef(String ref) {
        if (ref == null || ref.isBlank()) {
            return null;
        }
        List<String> langs = List.of("ja", "en");
        // 1) exact document-id match
        for (String lang : langs) {
            for (Map<String, String> m : globalSearch(ref, lang)) {
                if (ref.equalsIgnoreCase(m.getOrDefault("id", ""))) {
                    return m;
                }
            }
        }
        // 2) path-fragment match (source .md or served path contains the reference)
        for (String lang : langs) {
            for (Map<String, String> m : globalSearch(ref, lang)) {
                if (m.getOrDefault("srcPath", "").contains(ref) || m.getOrDefault("path", "").contains(ref)) {
                    return m;
                }
            }
        }
        return null;
    }

    /**
     * Handles {@code POST /api/build-(html|index|embedding)/<project>}. Runs a single build
     * stage for the named project and returns the elapsed time as JSON. The three stages mirror
     * the {@code --html} / {@code --index} / {@code --embedding} command-line options:
     * <ul>
     *   <li>{@code html} — static HTML ({@link Main#build})</li>
     *   <li>{@code index} — Lucene full-text index across all locales ({@link Main#reindexAll})</li>
     *   <li>{@code embedding} — embedding (RAG) vectors ({@link Main#ensureSemanticVectors}); if the
     *       embedding server is unreachable it logs a warning and skips (still reports ok)</li>
     *   <li>{@code all} — the {@code html}, {@code index}, and {@code embedding} stages in that order,
     *       so a single request rebuilds everything for the project</li>
     * </ul>
     *
     * @param ex    the HTTP exchange
     * @param name  the project name (path segment after the stage prefix)
     * @param stage one of {@code "html"}, {@code "index"}, {@code "embedding"}, {@code "all"}
     */
    private void handleBuildStage(HttpExchange ex, String name, String stage) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        Project proj = project(name);
        if (proj == null) {
            respond(ex, 404, "application/json", "{\"error\":\"Project not found\"}");
            return;
        }
        long start = System.currentTimeMillis();
        System.out.println("Build stage '" + stage + "' requested: " + name);
        try {
            runBuildStage(proj, stage, null);
            long elapsed = System.currentTimeMillis() - start;
            respond(ex, 200, "application/json",
                "{\"status\":\"ok\",\"project\":\"" + name + "\",\"stage\":\"" + stage + "\",\"ms\":" + elapsed + "}");
        } catch (IllegalArgumentException e) {
            respond(ex, 400, "application/json", "{\"error\":\"Unknown stage\"}");
        } catch (Exception e) {
            System.err.println("Build stage '" + stage + "' error for " + name + ": " + e.getMessage());
            respond(ex, 500, "application/json",
                "{\"status\":\"failed\",\"project\":" + jsonStr(name) + ",\"stage\":" + jsonStr(stage)
                + ",\"error\":\"Build stage failed\"}");
        }
    }

    /**
     * Handles {@code POST /api/build-async/<stage>/<project>}. Starts the build on its own thread
     * and answers at once with a job id to poll {@link #handleBuildStatus} with.
     */
    private void handleBuildAsync(HttpExchange ex, String rest) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        int slash = rest.indexOf('/');
        if (slash <= 0 || slash == rest.length() - 1) {
            respond(ex, 400, "application/json", "{\"error\":\"expected /api/build-async/<stage>/<project>\"}");
            return;
        }
        String stage = rest.substring(0, slash);
        String name = rest.substring(slash + 1);
        Project proj = project(name);
        if (proj == null) {
            respond(ex, 404, "application/json", "{\"error\":\"Project not found\"}");
            return;
        }
        System.out.println("Build stage '" + stage + "' started in background: " + name);
        var job = batchJobs.submit("build", name, (com.scivicslab.jobregistry.Job<BuildOutcome> j) -> {
            j.phase(stage);
            j.result(BuildOutcome.NOTHING_YET);
            runBuildStage(proj, stage, j);
            j.result(new BuildOutcome("", false));
        }, System.currentTimeMillis());
        respond(ex, 202, "application/json", buildJobJson(job));
    }

    /** Handles {@code GET /api/build-status?jobId=...}. */
    private void handleBuildStatus(HttpExchange ex) throws IOException {
        String id = queryParam(ex, "jobId");
        com.scivicslab.jobregistry.Job<?> job = id.isBlank() ? null : batchJobs.get(id);
        if (job == null) {
            respond(ex, 404, "application/json", "{\"error\":\"no such build job\"}");
            return;
        }
        respond(ex, 200, "application/json", buildJobJson(job));
    }

    /**
     * Handles {@code GET /api/link-check?project=<name>}: the same-site references in that project's
     * built pages that resolve to nothing, as {@code {"project","count","findings":[{"page","href","kind"}]}}.
     */
    private void handleLinkCheck(HttpExchange ex) throws IOException {
        Project p = project(queryParam(ex, "project"));
        if (p == null) {
            respond(ex, 404, "application/json", "{\"error\":\"no such project\"}");
            return;
        }
        List<LinkChecker.Finding> findings = LinkChecker.checkInternal(p.staticDir(), p.projectDir());
        StringBuilder sb = new StringBuilder("{\"project\":").append(jsonStr(p.name()))
                .append(",\"count\":").append(findings.size()).append(",\"findings\":[");
        for (int i = 0; i < findings.size(); i++) {
            LinkChecker.Finding f = findings.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"page\":").append(jsonStr(f.page()))
              .append(",\"href\":").append(jsonStr(f.href()))
              .append(",\"kind\":").append(jsonStr(f.kind().name())).append('}');
        }
        respond(ex, 200, "application/json", sb.append("]}").toString());
    }

    /**
     * The shape the button that started a build polls for. Distinct from {@link #importJobJson},
     * which the Batch Job list reads: that one speaks of pages and files, this one of the project
     * and the stage, and both read the same job.
     */
    private String buildJobJson(com.scivicslab.jobregistry.Job<?> job) {
        BuildOutcome r = job.result() instanceof BuildOutcome got ? got : BuildOutcome.NOTHING_YET;
        String state = switch (job.state()) {
            case RUNNING -> "running";
            case DONE -> "done";
            case ERROR -> "error";
            case CANCELLED -> "stopped";
        };
        String message = job.state() == com.scivicslab.jobregistry.Job.State.ERROR
                ? String.valueOf(job.error()) : r.message();
        return "{\"jobId\":" + jsonStr(job.id()) + ",\"state\":" + jsonStr(state)
                + ",\"project\":" + jsonStr(job.label())
                + ",\"stage\":" + jsonStr(job.phase() == null ? "" : job.phase())
                + ",\"ms\":" + (System.currentTimeMillis() - job.createdAtMs())
                + ",\"message\":" + jsonStr(message)
                + ",\"listChanged\":" + r.listChanged() + "}";
    }

    /**
     * Handles {@code POST /api/update-all-projects-async}. Starts {@link #updateAllProjectsCore}
     * on its own thread and answers at once with a job id to poll {@link #handleBuildStatus} with,
     * in the same shape {@link #handleBuildAsync} answers with. Updating the whole portal takes
     * tens of minutes, far longer than a browser holds a request open.
     */
    private void handleUpdateAllProjectsAsync(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        System.out.println("Update all projects started in background");
        var job = batchJobs.submit("update-all-projects", ALL_PROJECTS,
                (com.scivicslab.jobregistry.Job<BuildOutcome> j) -> {
            j.phase("starting");
            j.result(BuildOutcome.NOTHING_YET);
            int[] result = updateAllProjectsCore(j);
            int total = result[0], added = result[1], removed = result[2];
            boolean listChanged = added + removed > 0;
            j.result(new BuildOutcome(total + " project(s) updated"
                    + (listChanged ? " (" + added + " added, " + removed + " removed)" : ""),
                    listChanged));
        }, System.currentTimeMillis());
        respond(ex, 202, "application/json", buildJobJson(job));
    }

    /** The {@code project} a whole-portal job reports itself under, where one name will not do. */
    private static final String ALL_PROJECTS = "(all projects)";

    /**
     * Updates every project: rescans {@link #worksDir} for projects that are not registered yet,
     * rebuilds each registered project's static HTML and Lucene index, and refreshes its embedding
     * vectors. This is what the
     * portal's single "Update All Projects" button runs, and it subsumes what the former
     * {@code Scan Works Dir} and {@code Reindex All} buttons did separately.
     *
     * <p>The HTML, the indexes and the embeddings are three streams that start together, each going
     * through the projects one after another; none waits for another, because all three read the
     * Markdown. So the run takes as long as the longest stream. Only the Markdown that rule files
     * generate is brought up to date before them.</p>
     *
     * <p>A project the rescan discovers is built twice within the one run: {@link #scanWorksDirCore}
     * has to build its HTML and index before it can register it (a project's {@link LuceneSearcher}
     * actor opens the index directory when it is constructed), and the pass that follows rebuilds
     * it along with the rest. Discovery is rare and the outcome is correct, so registration is not
     * restructured to avoid the repeat.</p>
     *
     * <p>Shared by {@link #handleUpdateAllProjectsAsync} (REST) and the MCP
     * {@code update-all-projects} tool.</p>
     *
     * @param job the job whose phase carries progress to the browser, or {@code null} to run
     *            without reporting progress
     * @return {@code {projects updated, newly added, removed}} — the caller reports the last two so
     *         that a page showing the old list knows to redraw it
     * @throws Exception if the rescan or any build stage fails
     */
    private int[] updateAllProjectsCore(com.scivicslab.jobregistry.Job<?> job) throws Exception {
        System.out.println("Update all projects requested");
        reportProgress(job, "scanning " + worksDir);
        int[] scan = scanWorksDirCore();

        // A copy, so the rescan above cannot change what is walked.
        List<Project> targets = projects();
        int total = targets.size();

        for (Project p : targets) {
            BuildStages.regenerateMarkdown(p.projectDir().resolve("docs"));
        }

        // One project failing does not stop the others from being rebuilt; the run as a whole fails.
        List<String> failed = new ArrayList<>();
        UpdateStreams.run(message -> { if (job != null) job.phase(message); }, List.of(
                new UpdateStreams.Stream("html", at -> {
                    for (int i = 0; i < total; i++) {
                        Project p = targets.get(i);
                        at.accept("(" + (i + 1) + "/" + total + ") " + p.name());
                        if (!BuildStages.build(p.projectDir().resolve("docs"), p.staticDir(), false, threads)) {
                            failed.add(p.name());
                        }
                    }
                }),
                new UpdateStreams.Stream("index", at -> {
                    for (int i = 0; i < total; i++) {
                        Project p = targets.get(i);
                        at.accept("(" + (i + 1) + "/" + total + ") " + p.name());
                        BuildStages.reindexAll(p.projectDir(), false);
                    }
                }),
                new UpdateStreams.Stream("embedding", at -> embedProjects(at, targets))));
        reloadSemanticIndex();

        invalidatePrerequisiteOfIndex();
        if (!failed.isEmpty()) {
            throw new IOException("HTML build failed for " + failed.size() + " project(s); the previous pages are still served: "
                    + String.join(", ", failed));
        }
        System.out.println("Update all projects complete: " + total + " project(s), "
                + scan[1] + " added, " + scan[2] + " removed");
        return new int[]{total, scan[1], scan[2]};
    }

    /** Brings the projects' embedding vectors up to date, telling {@code at} each project and its document count. */
    private static void embedProjects(java.util.function.Consumer<String> at, List<Project> targets) {
        BuildStages.ensureSemanticVectors(targets.stream().map(Project::projectDir).toList(),
                (number, dir, done, total) -> at.accept("(" + number + "/" + targets.size() + ") " + targets.get(number - 1).name()
                        + (total == 0 ? "" : ", " + done + "/" + total + " documents")));
    }

    /** {@link #embedProjects} for a job that does nothing else meanwhile. */
    private static void embedProjects(com.scivicslab.jobregistry.Job<?> job, List<Project> targets) {
        embedProjects((String at) -> { if (job != null) job.phase("embedding " + at); }, targets);
    }

    /** Records one step of a long job, on the job the browser polls and on the server console. */
    private static void reportProgress(com.scivicslab.jobregistry.Job<?> job, String message) {
        if (job != null) {
            job.phase(message);
        }
        System.out.println("  " + message);
    }

    /**
     * Builds a project's HTML for an export.
     *
     * @return false when {@code BuildStages.build} reports that the build failed
     */
    private boolean rebuildHtmlOf(Project proj) {
        boolean built = BuildStages.build(proj.projectDir().resolve("docs"), proj.staticDir(), false, threads);
        if (built) invalidatePrerequisiteOfIndex();
        return built;
    }

    /**
     * Runs one build stage for a project: {@code html} (the pages of changed documents), {@code html-full}
     * (every page), {@code index}, {@code embedding}, or {@code all} (every page, index and embedding). Shared by {@link #handleBuildStage} (REST) and the MCP {@code build-*} tools.
     *
     * <p>A successful stage also marks the backward index stale. Editing a document's
     * {@code ## 参考文献} section and pressing Update or Rebuild is the ordinary way to publish that
     * edit, and without this the forward direction would answer from the edited file while the
     * backward direction went on answering from an index built before it — the same edit visible
     * from one end and not from the other. Every stage marks it, not only the ones that read the
     * sources, so that there is no stage a user has to remember is the exception.
     *
     * @param job the job whose phase carries progress to the browser, or {@code null} for none
     * @throws IllegalArgumentException if {@code stage} is none of the known stages
     */
    private void runBuildStage(Project proj, String stage, com.scivicslab.jobregistry.Job<?> job) throws Exception {
        switch (stage) {
            case "html" -> buildHtmlOrThrow(proj, true);
            case "html-full" -> buildHtmlOrThrow(proj, false);
            case "index" -> BuildStages.reindexAll(proj.projectDir(), false);
            case "embedding" -> {
                embedProjects(job, List.of(proj));
                reloadSemanticIndex();
            }
            case "all" -> {
                reportProgress(job, "html " + proj.name());
                buildHtmlOrThrow(proj, false);
                reportProgress(job, "index " + proj.name());
                BuildStages.reindexAll(proj.projectDir(), false);
                embedProjects(job, List.of(proj));
                reloadSemanticIndex();
            }
            default -> throw new IllegalArgumentException("Unknown stage: " + stage);
        }
        invalidatePrerequisiteOfIndex();
    }

    /** Builds a project's HTML; a build that reports failure is an error to every caller, not a silent success. */
    private void buildHtmlOrThrow(Project proj, boolean onlyChanged) throws IOException {
        Path docs = proj.projectDir().resolve("docs");
        boolean built = onlyChanged ? BuildStages.buildChanged(docs, proj.staticDir(), threads)
                : BuildStages.build(docs, proj.staticDir(), false, threads);
        if (!built) {
            throw new IOException("HTML build of " + proj.name() + " failed; the previous pages are still served");
        }
    }

    /**
     * Serves the current navbar labels for one project as JSON (development mode only).
     *
     * <p>Re-reads {@code docusaurus.config.ts} live and returns the {@code position: 'left'}
     * labels, so the portal's per-project label list can be refreshed in place without a full
     * page reload (the "Update project list" action).
     *
     * @param ex   the HTTP exchange
     * @param name the project name (path segment after {@code /api/navbar-labels/})
     * @throws IOException if writing the response fails
     */
    private void handleNavbarLabels(HttpExchange ex, String name) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        Project proj = project(name);
        if (proj == null) {
            respond(ex, 404, "application/json", "{\"error\":\"Project not found\"}");
            return;
        }
        List<String> labels = readNavbarLabels(proj.projectDir());
        StringBuilder json = new StringBuilder("{\"status\":\"ok\",\"labels\":[");
        for (int i = 0; i < labels.size(); i++) {
            if (i > 0) json.append(',');
            json.append(jsonStr(labels.get(i)));
        }
        json.append("]}");
        respond(ex, 200, "application/json", json.toString());
    }

    // ---- Portal index page --------------------------------------

    /** Writes one project's row of the Projects tab: its name, its navbar labels, its locales and its actions. */
    private void appendProjectRow(StringBuilder sb, Project p) throws IOException {
        List<String> labels = readNavbarLabels(p.projectDir());
        String[] i18n = Projects.readI18nConfig(p.projectDir());
        sb.append("    <div class=\"project-row\">\n");
        sb.append("      <div class=\"project-name\"><a class=\"project-link\" href=\"").append(escHtml(base.url("/" + p.name() + "/"))).append("\">").append(escHtml(p.name())).append("</a></div>\n");
        sb.append("      <div class=\"project-labels\" id=\"labels-").append(escHtml(p.name())).append("\">\n");
        for (String label : labels) {
            sb.append("        <span class=\"project-label\">").append(escHtml(label)).append("</span>\n");
        }
        sb.append("      </div>\n");
        if (i18n.length > 0) {
            sb.append("      <div class=\"project-locales\">\n");
            for (String loc : i18n) {
                sb.append("        <span class=\"locale-tag\">").append(escHtml(loc)).append("</span>\n");
            }
            sb.append("      </div>\n");
        }
            String nm = escHtml(p.name());
            sb.append("      <div class=\"project-actions\">\n");
            sb.append("        <select class=\"action-select\" id=\"action-").append(nm).append("\" title=\"Choose an action, then Run\">\n");
            sb.append("          <option value=\"all\">All</option>\n");
            sb.append("          <option value=\"html\">HTML</option>\n");
            sb.append("          <option value=\"html-full\">HTML (full)</option>\n");
            sb.append("          <option value=\"index\">Index</option>\n");
            sb.append("          <option value=\"embedding\">Embedding</option>\n");
            sb.append("          <option value=\"update-list\">Project list</option>\n");
            sb.append("        </select>\n");
            sb.append("        <button class=\"btn btn-build\" onclick=\"doAction('").append(nm).append("', this)\">Update</button>\n");
            sb.append("        <span class=\"build-status\" id=\"status-").append(nm).append("\"></span>\n");
                sb.append("      </div>\n");
            sb.append("    </div>\n");
    }

    /**
     * Renders and serves the portal index page listing all registered projects.
     * Each project row shows the project name (opening in a new tab), navbar labels
     * extracted from the Docusaurus config, and a build trigger button.
     * Supports multiple color themes via CSS custom properties.
     */
    private void servePortalIndex(HttpExchange ex) throws IOException {
        var sb = new StringBuilder();
        sb.append("""
            <!DOCTYPE html>
            <html lang="ja">
            <head>
              <meta charset="UTF-8">
              <meta name="viewport" content="width=device-width, initial-scale=1.0">
              <title>Documentation Portal</title>
              <link rel="icon" type="image/png" href="data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAACAAAAAgCAYAAABzenr0AAABhmlDQ1BJQ0MgcHJvZmlsZQAAKJF9kb1Lw1AUxU9TpSIVBwuKOGSoulgEFXGsVShChVArtOpg8tIPoUlDkuLiKLgWHPxYrDq4OOvq4CoIgh8g/gHipOgiJd6XFFrEeOHxfpx3z+G9+wChXmaa1REHNN0208mEmM2tiKFXBBBCP8YxKjPLmJWkFHzr6566qe5iPMu/78/qUfMWAwIicZwZpk28Tjy9aRuc94kjrCSrxOfEYyZdkPiR64rHb5yLLgs8M2Jm0nPEEWKx2MZKG7OSqRFPEUdVTad8IeuxynmLs1ausuY9+QvDeX15ieu0hpDEAhYhQYSCKjZQho0Y7TopFtJ0nvDxD7p+iVwKuTbAyDGPCjTIrh/8D37P1ipMTnhJ4QTQ+eI4H8NAaBdo1Bzn+9hxGidA8Bm40lv+Sh2Y+SS91tKiR0DvNnBx3dKUPeByBxh4MmRTdqUgLaFQAN7P6JtyQN8t0L3qza15jtMHIEOzSt0AB4fASJGy13ze3dU+t397mvP7AcbGcsiTQsldAAAABmJLR0QA/wD/AP+gvaeTAAAACXBIWXMAAAsTAAALEwEAmpwYAAAAB3RJTUUH6gEHFzIFX8+WRgAAABl0RVh0Q29tbWVudABDcmVhdGVkIHdpdGggR0lNUFeBDhcAAATTSURBVFjDxZfNjiRHFYW/cyOyut24Zc9gPBYW5glY8Qps2PGm3ltixQuw9gKQkYwAMQis8UxlZtzD4kZWVyPBjHszJZWUmVWlOHH+bpQy07zHV/CeX/0pP3r5Ovn21QCBZBDz7UfPJCOBAUVdH89ftBMfxfI0AF/+YeWPrwfqQBg1QzfREjUTARFJhGlRi0ck0Uxr0GQ+753f3P3kaRK82QELJ5DCBifYwinSkBa2SMCG9PzcxciGny6BE5xCMhYoVVTnlCLNcRkCh5ADZ2JBqgA93YRDkCBPgS9s1FtZz9MHG8yd68KM/Q4m/Nv3gz+9GmWqMMgo4M//fsPLzcRS2qtTPmgmmokOmn64XYKPb3rtOEHSRa63AvjttxtfvxnQymjRykhff3fm1W7UTZwgFmgtoZfh2gQVLekb3C8f0oBEtADb78bAusM2RLMJhBWgJPeSwQEM44CU0KC84BI5JTJNTkN0Q2apxrswkAljB7pguOhDxJj3USAkk4KQyVGLhUBRXvA0YFISdgeFfgLYE77b8mFlFT+vzoPX50Eb0LppCa2ZdU3WLVFCJCiTsLmJqN+m8KhNOmojHPSnZwquYvjVNyu/++dOHFp303ry+798z8tZOHEyywL9lHzz95V1JCygG9Bi+pK8eHbHB3edHK74ZUngFAjGVUydVxL867XJvaIS6KABDzF2VVZDZEDukHs9l6oJI8QewbYmt7e1mHMaLSv4FnhKpUrxA4AcsO+VtARaFXYttAlT3T5UwHIHb6oWCeNWVHuIHBBTew4DZjWOszyTRxsdAMYO2wqti1Z7B8RYa6FC6+LGJkeZLXZQE949E1HpyEiIWUj5UMHiaMv/iuHYzHqumFRESo6xidzmPUJUEnKrRbM9gDhAeZRcDl9M6KzYZU5vmLnQBOBR2u6XD4uJ3GCs5YuUGTNq3sFbbelIVITQ0ARQ/Z9hNOYGZgviY4N67IH1DIuFD240AWxgTKOMNJgRG0V5bpXtbHWvPOaCZw7LGw5QPEzGvGYgN9jX0qVP+qGSkducWpey0WVHXHlAE0ANqWNQJbaJFFE61lAy9EcM7Fw8kIbFIMS+wlh9yEVTRez5z2/YzzvqRj2JG4jFfP7jzrP7jhaqSxajSH79ycLSyheaTPzsg/5Ygm3lQr9mF4zVjO3SCmhmuN00bu8bcaqJ2BcTJ/P8+YnPPjrNwVWnn97NL1+cqiX/15nQA/btwZnOomtsBUIuSJrjWKoOsOo3Q+WPHMIuoatyXe33tkNp7mY7l655cCCTG3iDMYvIV4dKohpyIIis7+8lZ1Dl5TkN3wrAA7azr04qk+6cPTDvwWQTe0DXLKYA75Chiuc8bymqAFqqvPN/AeywrxW32mJJ8NMvbvl0XWgLLDfQT6bfQD/Vuy0QHdocRr/65JZfPLudLFXjfdiD/lYAyTSbZg3XdT81bn/UWOZiy1x8uTHLqRbvS03J5WQ+u1/44r7/8D8m3mA/zxRc9cBRmT6+WE5EKqB9eiCOHVtP+2fkFNt5HpdyygBcleIVO74M7IPqfTsOm08E8PEdjHMtNEJElH4xzwB7QDTXeSBgNGitpmhrdfzKATc/fH2UmT6fzV//kVe78uS0gGg24IO5Hl9L1W6f3jVCTwDwPv8d/weaTSqA/w1bXgAAAABJRU5ErkJggg==">
              <style>
            """);
        sb.append(HttpUtils.themeVariables());
        sb.append("""
                * { box-sizing: border-box; margin: 0; padding: 0; }
                body { font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif;
                       background: var(--bg-primary); color: var(--text-primary); min-height: 100vh; }
                header { background: var(--bg-secondary); color: var(--text-primary);
                         padding: 0.35rem 2rem; display: flex; align-items: center;
                         gap: 1.5rem; flex-wrap: wrap; border-bottom: 1px solid var(--border-color); }
                header h1 { font-size: 1.05rem; font-weight: 700; }
                header p { font-size: 0.82rem; color: var(--text-secondary); }
                #recent-btn { min-width: 10rem; justify-content: flex-start; }
                .header-right { display: flex; gap: 1rem; align-items: center; margin-left: auto; }
                select#theme-select { padding: 0.3rem 0.5rem; border-radius: 4px; font-size: 0.8rem;
                  border: 1px solid var(--border-color); background: var(--bg-tertiary);
                  color: var(--text-primary); cursor: pointer; }
                form.portal-search { display: flex; gap: 0.5rem; align-items: center; flex-wrap: wrap; }
                form.portal-search input[type=search] { padding: 0.35rem 0.8rem; border-radius: 4px;
                  border: 1px solid var(--border-color); background: var(--bg-primary);
                  color: var(--text-primary); font-size: 0.875rem; width: 200px; outline: none; }
                form.portal-search input[type=search]::placeholder { color: var(--text-secondary); }
                form.portal-search button { padding: 0.35rem 0.9rem; border-radius: 4px; border: none;
                  background: var(--accent-green); color: #fff; font-weight: 600; cursor: pointer; font-size: 0.875rem; }
                .portal-lang-radios { display: flex; gap: 0.5rem; font-size: 0.78rem; color: var(--text-secondary); }
                .portal-lang-radios label { cursor: pointer; white-space: nowrap; }
                .portal-lang-radios input[type=radio] { margin-right: 0.15rem; }
                main { max-width: 960px; margin: 2rem auto; padding: 0 1.5rem; }
                h2 { font-size: 0.8rem; color: var(--text-secondary); font-weight: 600;
                     text-transform: uppercase; letter-spacing: 0.06em;
                     margin-bottom: 0.75rem; border-bottom: 1px solid var(--border-color); padding-bottom: 0.4rem; }
                .portal-notice { background: var(--bg-secondary); border: 1px solid var(--border-color);
                                 border-left: 4px solid #d9822b; border-radius: 6px; padding: 0.6rem 0.9rem;
                                 margin-bottom: 1rem; font-size: 0.85rem; line-height: 1.5; }
                .portal-notice p { margin: 0.25rem 0; }
                .portal-notice code { font-family: monospace; }
                .project-list { background: var(--bg-secondary); border: 1px solid var(--border-color);
                                border-radius: 8px; overflow: hidden; }
                .project-row { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 14px;
                               padding: 9px 16px; border-bottom: 1px solid var(--border-color); }
                .project-row:last-child { border-bottom: none; }
                .project-series { border-bottom: 1px solid var(--border-color); }
                .project-series:last-child { border-bottom: none; }
                .project-series-name { cursor: pointer; padding: 9px 16px; font-size: 0.92rem; font-weight: 700;
                                       color: var(--text-primary); }
                .project-series-count { margin-left: 0.5rem; font-size: 0.78rem; font-weight: 400;
                                        color: var(--text-secondary); }
                .project-series .project-row { padding-left: 34px; border-top: 1px solid var(--border-color);
                                               border-bottom: none; }
                .project-name { font-size: 0.92rem; font-weight: 700; min-width: 0;
                                overflow-wrap: anywhere; }
                .project-name a { color: var(--text-primary); text-decoration: none; }
                .project-name a:hover { color: var(--accent-green); text-decoration: underline; }
                .project-labels { flex: 1 1 100%%; display: flex; flex-wrap: wrap; gap: 0.5rem; }
                .project-label { font-size: 0.78rem; color: var(--text-secondary); }
                .project-locales { display: flex; flex-wrap: wrap; gap: 0.3rem; margin-right: 0.5rem; }
                .locale-tag { font-size: 0.72rem; padding: 0.1rem 0.45rem; border-radius: 3px;
                              background: var(--bg-tertiary); color: var(--accent-green);
                              border: 1px solid var(--border-color); font-family: monospace; }
                .project-actions { display: flex; flex: 1 1 100%%; flex-wrap: wrap;
                                   gap: 0.5rem; align-items: center; }
                /* The one whole-portal action, directly above the list it acts on. */
                .project-actions-all { display: flex; flex-wrap: wrap; gap: 0.5rem;
                                       align-items: center; margin-bottom: 0.6rem; }
                .action-select { padding: 0.28rem 0.5rem; border-radius: 5px; font-size: 0.8rem;
                                 border: 1px solid var(--border-color); background: var(--bg-tertiary);
                                 color: var(--text-primary); cursor: pointer; }
                .btn { padding: 0.28rem 0.8rem; border-radius: 5px; font-size: 0.8rem;
                       font-weight: 600; cursor: pointer; border: 1px solid var(--border-color);
                       background: var(--bg-tertiary); color: var(--text-primary);
                       text-decoration: none; display: inline-flex; align-items: center; }
                .btn:hover { border-color: var(--accent-green); color: var(--accent-green); }
                .btn:disabled { opacity: 0.5; cursor: not-allowed; }
                .build-status { font-size: 0.75rem; color: var(--text-secondary); }
                /* Two-pane portal layout: left sidebar (project list) + right pane (iframe). */
                html, body { height: 100%%; }
                body { display: flex; flex-direction: column; height: 100vh; overflow: hidden; }
                header { flex: 0 0 auto; }
                #sidebar-toggle { font-size: 1rem; line-height: 1; padding: 0.3rem 0.6rem; }
                .portal-body { flex: 1 1 auto; display: flex; min-height: 0; }
                #portal-sidebar { flex: 0 0 auto; width: 480px; min-width: 220px; max-width: 90vw;
                                  overflow-y: auto;
                                  padding: 1.25rem 1.5rem 2rem;
                                  background: var(--bg-primary); }
                #portal-sidebar h2 { margin-top: 1.5rem; }
                #portal-sidebar h2:first-of-type { margin-top: 0; }
                body.sidebar-collapsed #portal-sidebar { display: none; }
                /* The left pane's menu: one dropdown, since the panels keep growing
                   (RevisionPanel_261120_oo01). Each option shows one .tab-panel. */
                .pane-menu-bar { margin-bottom: 1rem; padding-bottom: 0.6rem;
                                 border-bottom: 1px solid var(--border-color); }
                #pane-menu { width: 100%%; padding: 0.4rem; font-size: 0.9rem;
                             background: var(--bg-secondary); color: var(--text-primary);
                             border: 1px solid var(--border-color); border-radius: 4px; }
                .tab-panel[hidden] { display: none; }
                #simple-search { margin-bottom: 1.25rem; }
                #simple-search-input { width: 100%%; padding: 0.5rem 0.65rem; border-radius: 6px;
                  border: 1px solid var(--border-color); background: var(--bg-tertiary);
                  color: var(--text-primary); font-size: 0.875rem; resize: vertical;
                  font-family: inherit; line-height: 1.5; }
                .simple-search-row { margin-top: 0.4rem; display: flex; gap: 0.75rem; align-items: center; flex-wrap: wrap; }
                .search-types { display: flex; gap: 0.6rem; align-items: center;
                  font-size: 0.8rem; color: var(--text-secondary); }
                .search-types label { cursor: pointer; }
                .search-types input { margin-right: 0.15rem; }
                #simple-search-status { font-size: 0.8rem; color: var(--text-secondary); }
                .scope-list { display: flex; flex-direction: column; gap: 0.35rem; margin: 0.4rem 0 0.6rem; }
                .scope-row { display: flex; align-items: flex-start; gap: 0.4rem; font-size: 0.85rem;
                             color: var(--text-primary); }
                .scope-row label { cursor: pointer; flex: 1 1 auto; min-width: 0; overflow-wrap: anywhere; }
                .scope-mode { flex: 0 0 auto; padding: 0.15rem 0.25rem; font-size: 0.8rem; border-radius: 4px;
                              border: 1px solid var(--border-color); background: var(--bg-tertiary);
                              color: var(--text-primary); }
                .scope-query { display: block; font-family: monospace; font-size: 0.72rem;
                               color: var(--text-secondary); }
                .scope-remove { flex: 0 0 auto; }
                #scope-form { margin-top: 0.5rem; }
                #scope-form input[type=text] { width: 100%%; margin-bottom: 0.35rem; padding: 0.4rem 0.55rem;
                    border-radius: 6px; border: 1px solid var(--border-color); background: var(--bg-tertiary);
                    color: var(--text-primary); font-size: 0.8rem; font-family: monospace; }
                #scope-form p { font-size: 0.75rem; color: var(--text-secondary); margin: 0.3rem 0; }
                /* Import tab: a type picker (dropdown, so adding a type — arxiv, ... — doesn't
                   mean adding a sub-tab) followed by one panel per type, styled after
                   quarkus-english-drill's ingest_form.html. */
                .import-panel[hidden] { display: none; }

            .import-job { display: flex; align-items: center; gap: 0.6rem; padding: 0.35rem 0;
                          border-top: 1px solid var(--border, #333); font-size: 0.8rem; }
            .import-job-label { flex: 0 0 auto; font-weight: 600; max-width: 12rem;
                                overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
            .import-job-line { flex: 1 1 auto; color: var(--text-secondary, #aaa); }
                #tab-import .hint { font-size: 0.82rem; color: var(--text-secondary); margin: 0 0 0.6rem; }
                #tab-import .card { border: 1px solid var(--border-color); border-radius: 8px;
                                     padding: 0.75rem 0.9rem; background: var(--bg-tertiary); }
                #tab-import .field { margin-bottom: 0.5rem; }
                #tab-import .field:last-child { margin-bottom: 0; }
                #tab-import .field-label { display: block; font-size: 0.8rem;
                                            color: var(--text-secondary); margin-bottom: 0.25rem; }
                #tab-import .field input, #tab-import .field select {
                  width: 100%%; padding: 0.4rem 0.6rem; border-radius: 6px;
                  border: 1px solid var(--border-color); background: var(--bg-primary);
                  color: var(--text-primary); font-size: 0.85rem; box-sizing: border-box; }
                #tab-import .btn-row { margin-top: 0.6rem; display: flex; gap: 0.5rem; }
                /* Revise panel (RevisionPanel_261120_oo01). */
                #tab-revise .hint { font-size: 0.82rem; color: var(--text-secondary); margin: 0 0 0.6rem; }
                #tab-revise .card { border: 1px solid var(--border-color); border-radius: 8px; margin-bottom: 0.8rem;
                                    padding: 0.75rem 0.9rem; background: var(--bg-tertiary); }
                #tab-revise .card[hidden], #tab-revise .field[hidden], #tab-revise pre[hidden] { display: none; }
                #tab-revise .field { margin-bottom: 0.5rem; }
                #tab-revise .field-label { display: block; font-size: 0.8rem;
                                           color: var(--text-secondary); margin-bottom: 0.25rem; }
                #tab-revise select, #tab-revise textarea {
                  width: 100%%; padding: 0.4rem 0.6rem; border-radius: 6px; box-sizing: border-box;
                  border: 1px solid var(--border-color); background: var(--bg-primary);
                  color: var(--text-primary); font-size: 0.85rem; }
                #tab-revise pre { white-space: pre-wrap; font-size: 0.8rem; max-height: 14rem; overflow: auto;
                                  background: var(--bg-primary); padding: 0.5rem; border-radius: 6px; margin: 0.4rem 0 0; }
                .revise-proposal { border-top: 1px solid var(--border-color); padding: 0.5rem 0; font-size: 0.82rem; }
                .revise-proposal:first-child { border-top: none; }
                .revise-proposal .quote { font-family: monospace; color: var(--text-primary); }
                .revise-proposal .problem, .revise-proposal .fix { color: var(--text-secondary); margin-top: 0.2rem; }
                .revise-diff div { font-family: monospace; font-size: 0.78rem; white-space: pre-wrap; padding: 0 0.3rem; }
                .revise-diff .del { background: rgba(255, 80, 80, 0.18); text-decoration: line-through; }
                .revise-diff .add { background: rgba(80, 200, 120, 0.18); }
                .revise-warning { color: #e0a040; font-size: 0.82rem; margin-top: 0.4rem; }
                .doc-pane { flex: 1 1 auto; position: relative; min-width: 0; }
                #doc-frame { width: 100%%; height: 100%%; border: 0; display: block; background: #fff; }
                #doc-placeholder { position: absolute; inset: 0; display: flex; align-items: center;
                                   justify-content: center; padding: 2rem; text-align: center;
                                   color: var(--text-secondary); font-size: 0.95rem; pointer-events: none; }
                /* Draggable divider between the sidebar and the doc pane. */
                #pane-splitter { flex: 0 0 6px; cursor: col-resize; background: var(--border-color);
                                 border-left: 1px solid var(--border-color);
                                 border-right: 1px solid var(--border-color); }
                #pane-splitter:hover { background: var(--accent-green); }
                body.sidebar-collapsed #pane-splitter { display: none; }
                /* While dragging, freeze the iframe so it does not swallow the mouse. */
                body.pane-dragging { cursor: col-resize; user-select: none; }
                body.pane-dragging #doc-frame { pointer-events: none; }
                /* Narrow screens: stack the panes vertically instead of side by side. */
                @media (max-width: 700px) {
                  .portal-body { flex-direction: column; }
                  #portal-sidebar { width: auto !important; max-width: none; max-height: 45vh;
                                    border-bottom: 1px solid var(--border-color); }
                  #pane-splitter { display: none; }
                  .doc-pane { min-height: 55vh; }
                }
                /* Recently-viewed dropdown in the header. */
                .recent-dd { position: relative; }
                .recent-menu { display: none; position: absolute; top: calc(100%% + 4px); left: 0;
                               z-index: 500; background: var(--bg-secondary);
                               border: 1px solid var(--border-color); border-radius: 6px;
                               min-width: 220px; max-width: 360px; max-height: 60vh; overflow-y: auto;
                               box-shadow: 0 6px 18px rgba(0,0,0,0.3); padding: 4px; }
                .recent-dd.open .recent-menu { display: block; }
                .recent-menu a { display: block; padding: 5px 10px; border-radius: 4px;
                                 font-size: 0.82rem; color: var(--text-primary); text-decoration: none;
                                 white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
                .recent-menu a:hover { background: var(--bg-tertiary); color: var(--accent-green); }
                .recent-menu .recent-empty { padding: 6px 10px; color: var(--text-secondary);
                                             font-size: 0.8rem; }
              </style>
            </head>
            <body>
            <header>
              <button id="sidebar-toggle" class="btn" title="Toggle project list" aria-label="Toggle project list">&#9776;</button>
              <div>
                <h1>Documentation Portal</h1>
              </div>
              <div class="recent-dd" id="recent-dd">
                <button class="btn" id="recent-btn" type="button" title="Recently viewed pages">Recent &#9662;</button>
                <div class="recent-menu" id="recent-menu"></div>
              </div>
              <div class="header-right">
            """.formatted(projects().size()));
            sb.append("""
                <label style="font-size:0.8rem;color:var(--text-secondary)">Theme:
                  <select id="theme-select">
                    <option value="dark-catppuccin">Dark Catppuccin</option>
                    <option value="dark-nord">Dark Nord</option>
                    <option value="dark-blue">Dark Blue</option>
                    <option value="dark-green">Dark Green</option>
                    <option value="dark-red">Dark Red</option>
                    <option value="light-clean">Light Clean</option>
                    <option value="light-warm">Light Warm</option>
                    <option value="light-blue">Light Blue</option>
                    <option value="light-green">Light Green</option>
                    <option value="light-red">Light Red</option>
                  </select>
                </label>
            """);
        sb.append("""
              </div>
            </header>
            <div class="portal-body">
            <aside id="portal-sidebar">
            """);
        sb.append(PortalNotice.html(noticeFile));

            sb.append("""
              <div class="pane-menu-bar">
                <select id="pane-menu" aria-label="Left pane" onchange="selectTab(this.value)">
                  <option id="pane-option-projects" value="projects">Projects</option>
                  <option id="pane-option-advanced-search" value="advanced-search">Advanced Search</option>
                  <option id="pane-option-import" value="import">Import</option>
                  <option id="pane-option-batch" value="batch">Batch Job</option>
                  <option id="pane-option-export" value="export">Export</option>
                  <option id="pane-option-revise" value="revise">Revise</option>
                </select>
              </div>
              <div class="tab-panel" id="tab-advanced-search" hidden>
              <h2>Advanced Search</h2>
              <p style="font-size:0.82rem;color:var(--text-secondary);margin:0.6rem 0 0.75rem;">
                Enter keywords, or paste a paragraph of text, then pick a search type.</p>
              <textarea id="search-input" rows="6"
                placeholder="Type keywords, or paste a paragraph..."
                style="width:100%;padding:0.6rem 0.75rem;border-radius:6px;
                       border:1px solid var(--border-color);background:var(--bg-tertiary);
                       color:var(--text-primary);font-size:0.875rem;resize:vertical;
                       font-family:inherit;line-height:1.5;"></textarea>
              <div style="margin-top:0.5rem;display:flex;gap:0.75rem;align-items:center;flex-wrap:wrap;">
                <button class="btn" id="search-btn" onclick="doSearch()">Search</button>
                <span style="font-size:0.8rem;color:var(--text-secondary);display:flex;gap:0.6rem;align-items:center;">
                  <label style="cursor:pointer;"><input type="radio" name="search-type" value="fulltext" checked style="margin-right:0.15rem;">Keyword</label>
                  <label style="cursor:pointer;"><input type="radio" name="search-type" value="tfidf" style="margin-right:0.15rem;">TF-IDF</label>
                  <label style="cursor:pointer;"><input type="radio" name="search-type" value="embedding" style="margin-right:0.15rem;">Embedding</label>
                </span>
                <span id="search-status" style="font-size:0.8rem;color:var(--text-secondary);"></span>
              </div>
              <h2>Scope</h2>
              <p style="font-size:0.8rem;color:var(--text-secondary);margin:0.4rem 0;">
                Only searches in the pages of that category; Exclude searches without them.
                With No filter everywhere, every page is searched.</p>
              <div class="scope-list" id="scope-list"></div>
              <button class="btn" id="scope-add-toggle" onclick="toggleScopeForm()">+ Add search category</button>
              <span class="build-status" id="scope-status" style="margin-left:0.5rem;"></span>
              <div id="scope-form" hidden>
                <input type="text" id="scope-name" placeholder="Name, e.g. Documentation">
                <input type="text" id="scope-query" placeholder="path_idx:\\/doc_Base010\\/documentation\\/*">
                <p>A category is a Lucene query on <code>path_idx</code>, the path shown in each result
                   (<code>/project/page/</code>). Write each <code>/</code> as <code>\\/</code>.
                   Categories may overlap. &ldquo;Everything else&rdquo; selects the pages that no category selects.</p>
                <button class="btn" onclick="saveScope()">Save</button>
                <button class="btn" onclick="toggleScopeForm()">Cancel</button>
              </div>
              </div>
              <div class="tab-panel" id="tab-projects">
              <form id="simple-search" role="search">
                <textarea id="simple-search-input" rows="3" placeholder="Search all pages..."
                          aria-label="Search all pages" title="Shift+Enter searches"></textarea>
                <div class="simple-search-row">
                  <button class="btn" id="simple-search-btn" type="submit">Search</button>
                  <span class="search-types">
                    <label><input type="radio" name="simple-search-type" value="fulltext" checked>Keyword</label>
                    <label><input type="radio" name="simple-search-type" value="tfidf">TF-IDF</label>
                    <label><input type="radio" name="simple-search-type" value="embedding">Embedding</label>
                  </span>
                  <span id="simple-search-status"></span>
                </div>
              </form>
              <h2>Projects</h2>
              <div class="project-actions-all">
                <button class="btn btn-reload" id="update-all-projects-btn"
                        title="Rescan the works directory, then rebuild every project's HTML, index and embedding"
                        onclick="doUpdateAllProjects(this)">Update All Projects</button>
                <span class="build-status" id="update-all-projects-status"></span>
              </div>
              <div class="project-list">
            """);

        // Two levels: a series (the name without the digits at its end) opens to its projects; a series of one
        // project is that project alone (ProjectSeries_261121_oo01).
        Map<String, Project> projectOfName = new java.util.HashMap<>();
        for (Project p : projects()) projectOfName.put(p.name(), p);
        for (ProjectSeries.Group group : ProjectSeries.group(new ArrayList<>(projectOfName.keySet()))) {
            if (!group.isSeries()) {
                appendProjectRow(sb, projectOfName.get(group.projects().get(0)));
                continue;
            }
            sb.append("    <details class=\"project-series\" data-series=\"").append(escHtml(group.series())).append("\">\n");
            sb.append("      <summary class=\"project-series-name\">").append(escHtml(group.series()))
              .append("<span class=\"project-series-count\">").append(group.projects().size()).append("</span></summary>\n");
            for (String name : group.projects()) appendProjectRow(sb, projectOfName.get(name));
            sb.append("    </details>\n");
        }

        sb.append("  </div>\n"); // close .project-list
        // The series a reader opened stay open the next time the portal is opened in this browser.
        sb.append("""
            <script>
            (function () {
              var KEY = 'portal-open-series';
              var open = [];
              try { open = JSON.parse(localStorage.getItem(KEY) || '[]'); } catch (e) { open = []; }
              document.querySelectorAll('details.project-series').forEach(function (d) {
                if (open.indexOf(d.dataset.series) >= 0) d.open = true;
                d.addEventListener('toggle', function () {
                  var now = Array.prototype.map.call(document.querySelectorAll('details.project-series[open]'),
                    function (x) { return x.dataset.series; });
                  localStorage.setItem(KEY, JSON.stringify(now));
                });
              });
            })();
            </script>
            """);
            sb.append("  </div>\n"); // close .tab-panel#tab-projects

            sb.append("""
              <div class="tab-panel" id="tab-import" hidden>
              <div class="field">
                <span class="field-label">Import type</span>
                <select id="import-type">
                  <option value="pdf">PDF</option>
                  <option value="pdf-bulk">PDF (bulk directory)</option>
                  <option value="word">Word</option>
                  <option value="text">Text</option>
                  <option value="web">Web page</option>
                  <option value="video">Video</option>
                </select>
              </div>

              <section class="import-panel" id="import-panel-pdf">
                <p class="hint">Give the path of a PDF on this server. It is OCR'd page by page with the
                  chosen engine and written as Markdown, one file per batch of pages, under the chosen
                  project's docs/.</p>
                <div class="card">
                  <div class="field">
                    <span class="field-label">Project</span>
                    <select id="import-pdf-project"></select>
                  </div>
                  <div class="field">
                    <span class="field-label">Destination path (under docs/)</span>
                    <input type="text" id="import-pdf-dest" autocomplete="off" placeholder="papers/my-book">
                  </div>
                  <div class="field">
                    <span class="field-label">Title (optional)</span>
                    <input type="text" id="import-pdf-title" autocomplete="off" placeholder="defaults to the filename">
                  </div>
                  <div class="field">
                    <span class="field-label">OCR engine</span>
                    <select id="import-pdf-backend">
                      <option value="yomitoku">YomiToku (Japanese, multi-column)</option>
                      <option value="marker">Marker (math/LaTeX, GPU)</option>
                      <option value="yomitoku-marker">YomiToku + Marker (Japanese with math)</option>
                      <option value="text-layer">PDF text layer (no OCR; for PDFs made by TeX, Word, etc.)</option>
                    </select>
                  </div>
                  <div class="field">
                    <span class="field-label">Pages per file</span>
                    <input type="number" id="import-pdf-pages-per-file" value="10" min="1">
                  </div>
                  <div class="field">
                    <span class="field-label">Chapters</span>
                    <label><input type="checkbox" id="import-pdf-chapters">
                      Split into chapters (the local LLM judges where each chapter starts; files go under
                      Chap01, Chap02, ...)</label>
                  </div>
                  <div class="field">
                    <span class="field-label">PDF file path</span>
                    <input type="text" id="import-pdf-path" autocomplete="off" placeholder="/home/devteam/works/document.pdf">
                  </div>
                  <div class="btn-row">
                    <button class="btn" type="button" id="import-pdf-start">OCR &amp; save</button>
                  </div>
                </div>
              </section>

              <section class="import-panel" id="import-panel-pdf-bulk" hidden>
                <p class="hint">Give the path of a directory on this server. Every PDF directly inside it
                  (subdirectories are not entered) is OCR'd like a single PDF import, one job per file, and
                  written as Markdown under the chosen project's docs/. Each file's title is its filename.</p>
                <div class="card">
                  <div class="field">
                    <span class="field-label">Project</span>
                    <select id="import-pdf-bulk-project"></select>
                  </div>
                  <div class="field">
                    <span class="field-label">Destination path (under docs/)</span>
                    <input type="text" id="import-pdf-bulk-dest" autocomplete="off" placeholder="papers/my-books">
                  </div>
                  <div class="field">
                    <span class="field-label">OCR engine</span>
                    <select id="import-pdf-bulk-backend">
                      <option value="yomitoku">YomiToku (Japanese, multi-column)</option>
                      <option value="marker">Marker (math/LaTeX, GPU)</option>
                      <option value="yomitoku-marker">YomiToku + Marker (Japanese with math)</option>
                      <option value="text-layer">PDF text layer (no OCR; for PDFs made by TeX, Word, etc.)</option>
                    </select>
                  </div>
                  <div class="field">
                    <span class="field-label">Pages per file</span>
                    <input type="number" id="import-pdf-bulk-pages-per-file" value="10" min="1">
                  </div>
                  <div class="field">
                    <span class="field-label">Chapters</span>
                    <label><input type="checkbox" id="import-pdf-bulk-chapters">
                      Split every PDF into chapters (the local LLM judges where each chapter starts; each
                      PDF gets a directory of its own holding Chap01, Chap02, ...)</label>
                  </div>
                  <div class="field">
                    <span class="field-label">PDF directory path</span>
                    <input type="text" id="import-pdf-bulk-path" autocomplete="off" placeholder="/home/devteam/works/pdfs">
                  </div>
                  <div class="btn-row">
                    <button class="btn" type="button" id="import-pdf-bulk-start">OCR &amp; save all</button>
                  </div>
                </div>
              </section>

              <section class="import-panel" id="import-panel-word" hidden>
                <p class="hint">Give the path of a Word (.docx) document on this server. It is read directly
                  (no OCR) and written as one Markdown file under the chosen project's docs/. Embedded
                  images are kept alongside it, in the same directory.</p>
                <div class="card">
                  <div class="field">
                    <span class="field-label">Project</span>
                    <select id="import-word-project"></select>
                  </div>
                  <div class="field">
                    <span class="field-label">Destination path (under docs/)</span>
                    <input type="text" id="import-word-dest" autocomplete="off" placeholder="papers/my-book">
                  </div>
                  <div class="field">
                    <span class="field-label">Title (optional)</span>
                    <input type="text" id="import-word-title" autocomplete="off" placeholder="defaults to the filename">
                  </div>
                  <div class="field">
                    <span class="field-label">.docx file path</span>
                    <input type="text" id="import-word-path" autocomplete="off" placeholder="/home/devteam/works/document.docx">
                  </div>
                  <div class="btn-row"><button class="btn" type="button" id="import-word-start">Convert &amp; save</button></div>
                </div>
              </section>

              <section class="import-panel" id="import-panel-text" hidden>
                <p class="hint">Give the path of a plain text file on this server: a .txt, or an .htm whose
                  body is one &lt;pre&gt; block. Wrapped lines are joined into paragraphs, tables keep
                  their columns, and it is written as Markdown under the chosen project's docs/. A text longer than the
                  pages per file is divided between paragraphs; a page is a [[Page N]] mark, or 60 lines.</p>
                <div class="card">
                  <div class="field">
                    <span class="field-label">Project</span>
                    <select id="import-text-project"></select>
                  </div>
                  <div class="field">
                    <span class="field-label">Destination path (under docs/)</span>
                    <input type="text" id="import-text-dest" autocomplete="off" placeholder="papers/my-book">
                  </div>
                  <div class="field">
                    <span class="field-label">Title (optional)</span>
                    <input type="text" id="import-text-title" autocomplete="off" placeholder="defaults to the page title or filename">
                  </div>
                  <div class="field">
                    <span class="field-label">Text file path</span>
                    <input type="text" id="import-text-path" autocomplete="off" placeholder="/home/devteam/works/document.txt">
                  </div>
                  <div class="field">
                    <span class="field-label">Pages per file</span>
                    <input type="number" id="import-text-pages-per-file" value="10" min="1">
                  </div>
                  <div class="btn-row"><button class="btn" type="button" id="import-text-start">Convert &amp; save</button></div>
                </div>
              </section>

              <section class="import-panel" id="import-panel-web" hidden>
                <p class="hint">Give the URL of a web page. Its article text is extracted and written as
                  one Markdown file under the chosen project's docs/, and the images that text refers to
                  are downloaded alongside it. A page that is only preformatted text is divided like a
                  text file when it is longer than the pages per file.</p>
                <div class="card">
                  <div class="field">
                    <span class="field-label">Project</span>
                    <select id="import-web-project"></select>
                  </div>
                  <div class="field">
                    <span class="field-label">Destination path (under docs/)</span>
                    <input type="text" id="import-web-dest" autocomplete="off" placeholder="papers/my-book">
                  </div>
                  <div class="field">
                    <span class="field-label">Title (optional)</span>
                    <input type="text" id="import-web-title" autocomplete="off" placeholder="defaults to the page title">
                  </div>
                  <div class="field">
                    <span class="field-label">Directory / file name (optional)</span>
                    <input type="text" id="import-web-filename" autocomplete="off" placeholder="defaults to the title">
                  </div>
                  <div class="field">
                    <span class="field-label">Page URL</span>
                    <input type="text" id="import-web-url" autocomplete="off" placeholder="https://example.com/article">
                  </div>
                  <div class="field">
                    <span class="field-label">Pages per file</span>
                    <input type="number" id="import-web-pages-per-file" value="10" min="1">
                  </div>
                  <div class="btn-row"><button class="btn" type="button" id="import-web-start">Fetch &amp; save</button></div>
                </div>
              </section>

              <section class="import-panel" id="import-panel-video" hidden>
                <p class="hint">Give the URL of a video (YouTube, or anything else yt-dlp reads). It is
                  transcribed with Whisper and written as one Markdown file under the chosen project's
                  docs/. Transcription takes minutes, so it is listed under Batch Job while it runs.</p>
                <div class="card">
                  <div class="field">
                    <span class="field-label">Project</span>
                    <select id="import-video-project"></select>
                  </div>
                  <div class="field">
                    <span class="field-label">Destination path (under docs/)</span>
                    <input type="text" id="import-video-dest" autocomplete="off" placeholder="papers/my-book">
                  </div>
                  <div class="field">
                    <span class="field-label">Title (optional)</span>
                    <input type="text" id="import-video-title" autocomplete="off" placeholder="defaults to the video title">
                  </div>
                  <div class="field">
                    <span class="field-label">Directory / file name (optional)</span>
                    <input type="text" id="import-video-filename" autocomplete="off" placeholder="defaults to the title">
                  </div>
                  <div class="field">
                    <span class="field-label">Video URL</span>
                    <input type="text" id="import-video-url" autocomplete="off" placeholder="https://www.youtube.com/watch?v=...">
                  </div>
                  <div class="btn-row"><button class="btn" type="button" id="import-video-start">Transcribe &amp; save</button></div>
                </div>
              </section>

              <p class="hint" id="import-progress" style="white-space:pre-line;"></p>
              </div>

              <div class="tab-panel" id="tab-batch" hidden>
              <h2>Batch Job</h2>
              <p style="font-size:0.82rem;color:var(--text-secondary);margin:0.6rem 0 0.75rem;">
                Long-running work this server is doing, and what it did recently. Each one runs on
                its own, so starting another does not wait for these.</p>
              <div id="import-jobs"></div>
              <p class="hint" id="batch-empty">Nothing running.</p>
              </div>
              <div class="tab-panel" id="tab-export" hidden>
              <h2>Export</h2>
              <p class="hint">Every document under one directory of a project, as one PDF: in the order the
                sidebar shows them, with the directories as headings and a table of contents with page
                numbers. The project's HTML is rebuilt first. Making the PDF runs as a batch job.</p>
              <div class="card">
                <div class="field">
                  <span class="field-label">Project</span>
                  <select id="export-project"></select>
                </div>
                <div class="field">
                  <span class="field-label">Directory (under docs/)</span>
                  <select id="export-dir"></select>
                </div>
                <div class="field">
                  <span class="field-label">Orientation</span>
                  <select id="export-orientation">
                    <option value="auto" selected>Auto (each document as its tables need)</option>
                    <option value="portrait">Portrait (every page)</option>
                    <option value="landscape">Landscape (every page)</option>
                  </select>
                </div>
                <button class="btn btn-primary" id="export-start" type="button">Make PDF</button>
                <span class="hint" id="export-status"></span>
              </div>
              <div id="export-jobs"></div>
              </div>
              <div class="tab-panel" id="tab-revise" hidden>
              <h2>Revise</h2>
              <p class="hint">Select a part of the document on the right, take it in, choose what to apply, and look
                at the proposals. The revised text is written back to the Markdown file only after you have seen
                the difference. Every revision is recorded, written back or not.</p>
              <div class="card">
                <button class="btn btn-primary" id="revise-take" type="button">Take in the selection</button>
                <div class="hint" id="revise-target" style="margin-top:0.5rem"></div>
                <pre id="revise-original" hidden></pre>
                <div class="revise-warning" id="revise-generated" hidden></div>
              </div>
              <div class="card" id="revise-ask-card" hidden>
                <div class="field">
                  <span class="field-label">Apply</span>
                  <select id="revise-kind">
                    <option value="propose">Propose fixes</option>
                    <option value="antipattern">An antipattern</option>
                    <option value="free">My own instruction</option>
                  </select>
                </div>
                <div class="field" id="revise-antipattern-field" hidden>
                  <span class="field-label">Antipattern</span>
                  <select id="revise-antipattern"></select>
                </div>
                <div class="field" id="revise-free-field" hidden>
                  <span class="field-label">Instruction</span>
                  <textarea id="revise-free" rows="3"></textarea>
                </div>
                <div class="field">
                  <span class="field-label">Ask</span>
                  <select id="revise-asker">
                    <option value="local">The local LLM (quick)</option>
                    <option value="chat">A chat-ui conversation (harder revisions)</option>
                  </select>
                </div>
                <div class="field" id="revise-chat-field" hidden>
                  <span class="field-label">chat-ui node and conversation</span>
                  <select id="revise-chat-node"></select>
                  <textarea id="revise-chat-target" rows="1" placeholder="project1/chat-01"></textarea>
                </div>
                <button class="btn btn-primary" id="revise-propose" type="button">Ask for proposals</button>
                <span class="hint" id="revise-status"></span>
              </div>
              <div class="card" id="revise-proposals-card" hidden>
                <div id="revise-proposals"></div>
                <button class="btn btn-primary" id="revise-make" type="button">Make the revised text</button>
              </div>
              <div class="card" id="revise-diff-card" hidden>
                <div class="revise-diff" id="revise-diff"></div>
                <div class="field" style="margin-top:0.5rem">
                  <span class="field-label">Revised text (you may edit it)</span>
                  <textarea id="revise-revised" rows="8"></textarea>
                </div>
                <button class="btn btn-primary" id="revise-write" type="button">Write back</button>
                <button class="btn" id="revise-discard" type="button">Discard</button>
              </div>
              </div>
              <script>
              (function () {
                // RevisionPanel_261120_oo01: one revision at a time, recorded when it is written back or dropped.
                var st = null;
                var $ = function (id) { return document.getElementById(id); };
                function say(text, bad) {
                  $('revise-status').textContent = text || '';
                  $('revise-status').style.color = bad ? '#e06060' : 'var(--text-secondary)';
                }
                async function post(action, body) {
                  var r = await fetch(BASE + '/api/revise/' + action, {method: 'POST',
                    headers: {'Content-Type': 'application/json'}, body: JSON.stringify(body)});
                  var j = {};
                  try { j = await r.json(); } catch (e) {}
                  if (!r.ok) throw new Error(j.error || ('HTTP ' + r.status));
                  return j;
                }
                function blockOf(node) {
                  while (node && !(node.nodeType === 1 && /^(P|LI|H[1-6]|PRE|TABLE|BLOCKQUOTE)$/.test(node.tagName))) {
                    node = node.parentNode;
                  }
                  return node;
                }
                async function record(written) {
                  if (!st || st.logged || !st.proposals) return;
                  st.logged = true;
                  try {
                    await post('log', {path: st.path, lines: st.fromLine + '-' + st.toLine, original: st.original,
                      instruction: st.instruction, proposals: st.proposals, accepted: st.accepted || [],
                      revised: st.revised || null, written: written});
                  } catch (e) { say('Could not record the revision: ' + e.message, true); }
                }
                function reset() {
                  ['revise-ask-card', 'revise-proposals-card', 'revise-diff-card', 'revise-original', 'revise-generated']
                    .forEach(function (id) { $(id).hidden = true; });
                  $('revise-target').textContent = '';
                  say('');
                }
                $('revise-kind').addEventListener('change', async function () {
                  var k = this.value;
                  $('revise-antipattern-field').hidden = k !== 'antipattern';
                  $('revise-free-field').hidden = k !== 'free';
                  if (k === 'antipattern' && !$('revise-antipattern').options.length) {
                    try {
                      var list = await (await fetch(BASE + '/api/revise/antipatterns')).json();
                      list.forEach(function (a) {
                        var o = document.createElement('option'); o.value = a.id; o.textContent = a.title;
                        $('revise-antipattern').appendChild(o);
                      });
                    } catch (e) { say('Could not list the antipatterns: ' + e.message, true); }
                  }
                });
                $('revise-take').addEventListener('click', async function () {
                  await record(false);
                  reset();
                  var frame = $('doc-frame');
                  var win = frame && frame.contentWindow;
                  var sel = win && win.getSelection();
                  if (!sel || sel.isCollapsed) { $('revise-target').textContent = 'Select some text in the document first.'; return; }
                  var vf = win.document.getElementById('view-format');
                  var path = vf && vf.dataset.path;
                  if (!path) { $('revise-target').textContent = 'This page has no Markdown source to revise.'; return; }
                  var a = blockOf(sel.anchorNode), b = blockOf(sel.focusNode);
                  if (!a || !b) { $('revise-target').textContent = 'The selection is not inside a paragraph, list, heading, table or code block.'; return; }
                  try {
                    var l = await post('locate', {path: path, start: a.textContent, end: b.textContent});
                    st = {path: l.path, fromLine: l.fromLine, toLine: l.toLine, hash: l.hash, original: l.original};
                    $('revise-target').textContent = l.path + '  lines ' + l.fromLine + '-' + l.toLine;
                    $('revise-original').textContent = l.original;
                    $('revise-original').hidden = false;
                    if (l.generated) {
                      $('revise-generated').textContent = 'This file is generated from a .lisp rule file beside it; '
                        + 'it cannot be written back here.';
                      $('revise-generated').hidden = false;
                    }
                    $('revise-ask-card').hidden = false;
                  } catch (e) { $('revise-target').textContent = e.message; }
                });
                $('revise-asker').addEventListener('change', async function () {
                  $('revise-chat-field').hidden = this.value !== 'chat';
                  if (this.value === 'chat' && !$('revise-chat-node').options.length) {
                    try {
                      var nodes = await (await fetch(BASE + '/api/revise/chat-nodes')).json();
                      nodes.forEach(function (n) {
                        var o = document.createElement('option'); o.value = n; o.textContent = n;
                        $('revise-chat-node').appendChild(o);
                      });
                      if (!nodes.length) say('No chat-ui node is known.', true);
                    } catch (e) { say('Could not list the chat-ui nodes: ' + e.message, true); }
                  }
                });
                function sleep(ms) { return new Promise(function (r) { setTimeout(r, ms); }); }
                // A conversation answers when its turn ends, which may take minutes: read where the request stands.
                async function askConversation(kind, value) {
                  var node = $('revise-chat-node').value, chat = $('revise-chat-target').value.trim();
                  if (!node || !chat) throw new Error('Choose a node and name a conversation, e.g. project1/chat-01.');
                  st.instruction.asked = node + ' ' + chat;
                  var sent = await post('ask-chat', {node: node, chat: chat, path: st.path, fromLine: st.fromLine,
                    toLine: st.toLine, hash: st.hash, kind: kind, value: value});
                  var started = Date.now();
                  while (Date.now() - started < 60 * 60 * 1000) {
                    say('Waiting for ' + chat + ' on ' + node + ' (' + Math.round((Date.now() - started) / 1000) + ' s)...');
                    await sleep(3000);
                    var r = await fetch(BASE + '/api/revise/ask-chat?id=' + encodeURIComponent(sent.requestId));
                    var j = await r.json();
                    if (!r.ok) throw new Error(j.error || ('HTTP ' + r.status));
                    if (j.answered) return j;
                  }
                  throw new Error('No reply within an hour; the request may still be answered later.');
                }
                $('revise-propose').addEventListener('click', async function () {
                  if (!st) return;
                  var kind = $('revise-kind').value;
                  var value = kind === 'antipattern' ? $('revise-antipattern').value : kind === 'free' ? $('revise-free').value : '';
                  st.instruction = {kind: kind, value: value};
                  st.proposals = null; st.accepted = null; st.revised = null; st.logged = false;
                  $('revise-proposals-card').hidden = true; $('revise-diff-card').hidden = true;
                  var byChat = $('revise-asker').value === 'chat';
                  say(byChat ? 'Sending the request...' : 'Asking the local LLM...');
                  try {
                    var j = byChat ? await askConversation(kind, value)
                      : await post('proposals', {path: st.path, fromLine: st.fromLine, toLine: st.toLine,
                          hash: st.hash, kind: kind, value: value});
                    st.proposals = j.proposals;
                    var box = $('revise-proposals'); box.innerHTML = '';
                    if (!j.proposals.length) { say('No proposals.'); return; }
                    j.proposals.forEach(function (p, i) {
                      var row = document.createElement('label'); row.className = 'revise-proposal'; row.style.display = 'block';
                      var cb = document.createElement('input'); cb.type = 'checkbox'; cb.dataset.index = i;
                      var q = document.createElement('span'); q.className = 'quote'; q.textContent = ' ' + p.quote;
                      var pr = document.createElement('div'); pr.className = 'problem'; pr.textContent = p.problem;
                      var fx = document.createElement('div'); fx.className = 'fix'; fx.textContent = '-> ' + p.fix;
                      row.appendChild(cb); row.appendChild(q); row.appendChild(pr); row.appendChild(fx);
                      box.appendChild(row);
                    });
                    $('revise-proposals-card').hidden = false;
                    say(j.proposals.length + ' proposal(s). Check the ones to take.');
                  } catch (e) { say(e.message, true); }
                });
                function diffLines(a, b) {
                  var x = a.split('\\n'), y = b.split('\\n'), n = x.length, m = y.length, t = [];
                  for (var i = 0; i <= n; i++) { t.push(new Array(m + 1).fill(0)); }
                  for (i = n - 1; i >= 0; i--) for (var j = m - 1; j >= 0; j--)
                    t[i][j] = x[i] === y[j] ? t[i + 1][j + 1] + 1 : Math.max(t[i + 1][j], t[i][j + 1]);
                  var out = [], p = 0, q = 0;
                  while (p < n && q < m) {
                    if (x[p] === y[q]) { out.push(['', x[p]]); p++; q++; }
                    else if (t[p + 1][q] >= t[p][q + 1]) { out.push(['del', x[p++]]); }
                    else { out.push(['add', y[q++]]); }
                  }
                  while (p < n) out.push(['del', x[p++]]);
                  while (q < m) out.push(['add', y[q++]]);
                  return out;
                }
                $('revise-make').addEventListener('click', async function () {
                  if (!st || !st.proposals) return;
                  var checked = Array.prototype.slice.call(document.querySelectorAll('#revise-proposals input:checked'))
                    .map(function (c) { return parseInt(c.dataset.index, 10); });
                  if (!checked.length) { say('Check at least one proposal.', true); return; }
                  st.accepted = checked;
                  say('Making the revised text...');
                  try {
                    var j = await post('apply-proposals', {original: st.original,
                      proposals: checked.map(function (i) { return st.proposals[i]; })});
                    st.revised = j.revised;
                    var box = $('revise-diff'); box.innerHTML = '';
                    diffLines(st.original, j.revised).forEach(function (d) {
                      var div = document.createElement('div'); div.className = d[0];
                      div.textContent = (d[0] === 'del' ? '- ' : d[0] === 'add' ? '+ ' : '  ') + d[1];
                      box.appendChild(div);
                    });
                    $('revise-revised').value = j.revised;
                    $('revise-diff-card').hidden = false;
                    say('Check the difference, then write it back.');
                  } catch (e) { say(e.message, true); }
                });
                $('revise-write').addEventListener('click', async function () {
                  if (!st) return;
                  st.revised = $('revise-revised').value;
                  say('Writing back and rebuilding the page...');
                  try {
                    await post('write', {path: st.path, fromLine: st.fromLine, toLine: st.toLine, hash: st.hash,
                      revised: st.revised});
                    await record(true);
                    st = null;
                    reset();
                    say('Written back.');
                    $('doc-frame').contentWindow.location.reload();
                  } catch (e) { say(e.message, true); }
                });
                $('revise-discard').addEventListener('click', async function () {
                  await record(false);
                  st = null;
                  reset();
                  say('Discarded.');
                });
              })();
              </script>
            """);

        sb.append("<script>var BASE = " + jsonStr(base.prefix()) + ";</script>\n");
        sb.append("</aside>\n");
        sb.append("<div id=\"pane-splitter\" title=\"Drag to resize\"></div>\n");
        sb.append("<div class=\"doc-pane\">\n");
        sb.append("  <iframe id=\"doc-frame\" name=\"doc-frame\" title=\"Documentation\"></iframe>\n");
        sb.append("  <div id=\"doc-placeholder\">Select a project on the left to view it here.</div>\n");
        sb.append("</div>\n");
        sb.append("</div>\n");
            sb.append("""
            <script>
            (function() {
              const sel = document.getElementById('theme-select');
              const saved = localStorage.getItem('portal-theme') || 'dark-catppuccin';
              document.documentElement.setAttribute('data-theme', saved);
              sel.value = saved;
              sel.addEventListener('change', function() {
                document.documentElement.setAttribute('data-theme', this.value);
                localStorage.setItem('portal-theme', this.value);
                // Push the theme into the right-pane doc live (same origin). Newly loaded docs
                // apply portal-theme themselves on load, so this only covers the already-open doc.
                var f = document.getElementById('doc-frame');
                try {
                  if (f && f.contentDocument && f.contentDocument.documentElement)
                    f.contentDocument.documentElement.setAttribute('data-theme', this.value);
                } catch (e) {}
              });
            })();
            // Re-read docusaurus.config.ts live and re-render one project row's navbar labels in place.
            // Returns the number of labels rendered, or -1 when the server reports an error.
            async function renderLabels(name) {
              const r = await fetch(BASE + '/api/navbar-labels/' + encodeURIComponent(name));
              const j = await r.json();
              if (j.status !== 'ok') return -1;
              const box = document.getElementById('labels-' + name);
              box.replaceChildren();
              for (const lb of j.labels) {
                const span = document.createElement('span');
                span.className = 'project-label';
                span.textContent = lb;
                box.appendChild(span);
              }
              return j.labels.length;
            }
            // Where a running build is, as the server words it, and for how long it has run.
            function buildProgress(j) {
              const s = Math.round(j.ms / 1000);
              return (j.stage || 'starting') + ' - ' + (s < 60 ? s + 's' : Math.floor(s / 60) + 'm ' + (s % 60) + 's');
            }
            async function doAction(name, btn) {
              const action = document.getElementById('action-' + name).value;
              const status = document.getElementById('status-' + name);
              const label = btn.textContent;
              btn.disabled = true;
              btn.textContent = '...';
              status.textContent = '';
              status.style.color = 'var(--text-secondary)';
              try {
                if (action === 'update-list') {
                  const n = await renderLabels(name);
                  if (n >= 0) {
                    status.textContent = 'list updated (' + n + ')';
                    status.style.color = 'var(--accent-green)';
                  } else {
                    status.textContent = 'Error: unknown';
                    status.style.color = '#e06060';
                  }
                } else {
                  // Started, then polled: a whole-project build takes minutes, and waiting for the
                  // response held this button on '...' for all of it.
                  const started = await fetch(BASE + '/api/build-async/' + action + '/' + encodeURIComponent(name),
                                              {method: 'POST'});
                  const s0 = await started.json();
                  refreshImportJobs();   // it is a Batch Job: show it there now
                  let j = s0;
                  while (j.state === 'running') {
                    status.textContent = buildProgress(j);
                    await new Promise(res => setTimeout(res, 1500));
                    const r2 = await fetch(BASE + '/api/build-status?jobId=' + encodeURIComponent(s0.jobId));
                    j = await r2.json();
                  }
                  if (j.state === 'done') {
                    // 'all' rebuilds HTML/index/embedding; also refresh the navbar labels so the row
                    // reflects every action in the dropdown at once.
                    if (action === 'all') { await renderLabels(name); }
                    status.textContent = action + ' done (' + j.ms + 'ms)';
                    status.style.color = 'var(--accent-green)';
                  } else {
                    status.textContent = 'Error: ' + (j.error || j.message || 'unknown');
                    status.style.color = '#e06060';
                  }
                }
              } catch (e) {
                status.textContent = 'Error: ' + e.message;
                status.style.color = '#e06060';
              }
              btn.disabled = false;
              btn.textContent = label;
            }
            // Both search forms: plain Enter is a newline in the text, Shift+Enter searches.
            function searchOnShiftEnter(id, run) {
              document.getElementById(id).addEventListener('keydown', function(e) {
                if (e.key === 'Enter' && e.shiftKey) { e.preventDefault(); run(); }
              });
            }
            // The search above the project list: every page, whatever is chosen in Advanced Search,
            // since those choices are not visible here.
            function doSimpleSearch() { runSearch('simple-search-input', 'simple-search-type', 'simple-search-status', ''); }
            // Advanced Search: the same search, narrowed by the categories chosen under Scope.
            function doSearch() { runSearch('search-input', 'search-type', 'search-status', chosenScopes().join(',')); }
            searchOnShiftEnter('simple-search-input', doSimpleSearch);
            searchOnShiftEnter('search-input', doSearch);
            document.getElementById('simple-search').addEventListener('submit', function(e) {
              e.preventDefault();
              doSimpleSearch();
            });
            // Three search types (each always searches every locale). Server endpoints:
            //   fulltext  -> GET  /search?q=          (Lucene full-text)
            //   tfidf     -> POST /find-related (text) (Lucene MoreLikeThis)
            //   embedding -> GET  /search-semantic?q= (vector similarity)
            function runSearch(inputId, typeName, statusId, scopes) {
              const status = document.getElementById(statusId);
              const text = document.getElementById(inputId).value.trim();
              if (!text) {
                status.textContent = 'Please enter some text.';
                status.style.color = 'var(--text-secondary)';
                return;
              }
              const ph = document.getElementById('doc-placeholder');
              if (ph) ph.style.display = 'none';
              const typeEl = document.querySelector('input[name="' + typeName + '"]:checked');
              const type = typeEl ? typeEl.value : 'fulltext';
              const scopeQuery = scopes ? '&scopes=' + encodeURIComponent(scopes) : '';
              if (type === 'fulltext') {
                loadInFrame('/search?q=' + encodeURIComponent(text) + scopeQuery);
              } else if (type === 'embedding') {
                loadInFrame('/search-semantic?q=' + encodeURIComponent(text) + scopeQuery);
              } else {
                const form = document.createElement('form');
                form.method = 'POST'; form.action = BASE + '/find-related'; form.target = 'doc-frame';
                form.style.display = 'none';
                const tInput = document.createElement('input');
                tInput.type = 'hidden'; tInput.name = 'text'; tInput.value = text;
                form.appendChild(tInput);
                const sInput = document.createElement('input');
                sInput.type = 'hidden'; sInput.name = 'scopes'; sInput.value = scopes;
                form.appendChild(sInput);
                document.body.appendChild(form);
                form.submit();
                document.body.removeChild(form);
              }
              status.textContent = 'Showing results in the right pane.';
              status.style.color = 'var(--accent-green)';
            }
            // ---- Search scopes: search only in a category, or without it ----
            function scopeStatus(msg, bad) {
              var el = document.getElementById('scope-status');
              el.textContent = msg || '';
              el.style.color = bad ? '#e55' : 'var(--text-secondary)';
            }
            // "c1" for a category set to Only, "-c1" for one set to Exclude: the server's scopes parameter.
            function chosenScopes() {
              return Array.prototype.filter.call(document.querySelectorAll('.scope-mode'), function(m) { return m.value; })
                .map(function(m) { return (m.value === 'exclude' ? '-' : '') + m.dataset.id; });
            }
            function renderScopes(data) {
              var saved = [];
              try { saved = JSON.parse(localStorage.getItem('portal-scopes-ticked') || '[]'); } catch (e) { saved = []; }
              var list = document.getElementById('scope-list');
              list.textContent = '';
              var rows = data.categories.map(function(c) { return { id: c.id, name: c.name, query: c.query, removable: true }; });
              rows.push({ id: data.rest.id, name: data.rest.name, query: 'every page that no category above selects', removable: false });
              rows.forEach(function(r) {
                var row = document.createElement('div'); row.className = 'scope-row';
                var label = document.createElement('label');
                var mode = document.createElement('select'); mode.className = 'scope-mode'; mode.dataset.id = r.id;
                mode.id = 'scope-mode-' + r.id; label.htmlFor = mode.id;
                [['', 'No filter'], ['only', 'Only'], ['exclude', 'Exclude']].forEach(function(o) { mode.add(new Option(o[1], o[0])); });
                mode.value = saved.indexOf(r.id) >= 0 ? 'only' : saved.indexOf('-' + r.id) >= 0 ? 'exclude' : '';
                mode.addEventListener('change', function() { localStorage.setItem('portal-scopes-ticked', JSON.stringify(chosenScopes())); });
                row.appendChild(mode);
                label.appendChild(document.createTextNode(r.name));
                var q = document.createElement('span'); q.className = 'scope-query'; q.textContent = r.query;
                label.appendChild(q);
                row.appendChild(label);
                if (r.removable) {
                  var rm = document.createElement('button'); rm.className = 'btn scope-remove'; rm.textContent = 'Remove';
                  rm.addEventListener('click', function() { removeScope(r.id, r.name); });
                  row.appendChild(rm);
                }
                list.appendChild(row);
              });
            }
            async function loadScopes() {
              try {
                var res = await fetch(BASE + '/api/search-scopes');
                renderScopes(await res.json());
              } catch (e) { scopeStatus('Cannot load the search scopes: ' + e.message, true); }
            }
            function toggleScopeForm() {
              var f = document.getElementById('scope-form');
              f.hidden = !f.hidden;
              scopeStatus('');
              if (!f.hidden) document.getElementById('scope-name').focus();
            }
            async function saveScope() {
              var name = document.getElementById('scope-name').value;
              var query = document.getElementById('scope-query').value;
              var res = await fetch(BASE + '/api/search-scopes', { method: 'POST',
                headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ name: name, query: query }) });
              var data = await res.json();
              if (!res.ok) { scopeStatus(data.error || 'The category was not saved.', true); return; }
              document.getElementById('scope-name').value = '';
              document.getElementById('scope-query').value = '';
              document.getElementById('scope-form').hidden = true;
              scopeStatus('');
              renderScopes(data);
            }
            async function removeScope(id, name) {
              if (!confirm('Remove the category "' + name + '"?')) return;
              var res = await fetch(BASE + '/api/search-scopes?id=' + encodeURIComponent(id), { method: 'DELETE' });
              var data = await res.json();
              if (!res.ok) { scopeStatus(data.error || 'The category was not removed.', true); return; }
              renderScopes(data);
            }
            loadScopes();
            function selectTab(name) {
              document.querySelectorAll('.tab-panel').forEach(function(p) { p.hidden = (p.id !== 'tab-' + name); });
              var menu = document.getElementById('pane-menu');
              if (menu && menu.value !== name) menu.value = name;
              localStorage.setItem('portal-active-tab', name);
              if ((name === 'batch' || name === 'export') && typeof refreshImportJobs === 'function') refreshImportJobs();
              if (name === 'export' && typeof populateExport === 'function') populateExport();
            }
            // A name stored before a tab was renamed (such as "search", now "advanced-search") matches
            // no panel, which would hide all of them and leave the sidebar blank.
            (function () {
              var stored = localStorage.getItem('portal-active-tab') || 'projects';
              selectTab(document.getElementById('tab-' + stored) ? stored : 'projects');
            })();
            (function () {
              // Import type picker: a dropdown rather than sub-tabs, since the list of types keeps
              // growing (PDF, Word, web, video, and arxiv later) — a dropdown scales, a row of
              // tabs doesn't.
              var picker = document.getElementById('import-type');
              if (!picker) return;
              function selectImportType(name) {
                document.querySelectorAll('.import-panel').forEach(function (panel) {
                  panel.hidden = (panel.id !== 'import-panel-' + name);
                });
                try { sessionStorage.setItem('importType', name); } catch (e) {}
              }
              picker.addEventListener('change', function () { selectImportType(picker.value); });
              var saved;
              try { saved = sessionStorage.getItem('importType'); } catch (e) {}
              if (saved && document.getElementById('import-panel-' + saved)) {
                picker.value = saved;
                selectImportType(saved);
              }
              populateImportProjects();
            })();
            // Every Import panel picks its own project, so all four dropdowns are filled and
            // remembered the same way. A function declaration, not a var: populateImportProjects()
            // is called from the type-picker block above this point, and a var would still be
            // undefined there.
            function importProjectSelectIds() {
              return ['import-pdf-project', 'import-pdf-bulk-project', 'import-word-project',
                'import-text-project', 'import-web-project', 'import-video-project'];
            }
            function populateImportProjects() {
              var names = Array.prototype.map.call(
                document.querySelectorAll('.project-name a.project-link'), function(a) { return a.textContent; });
              importProjectSelectIds().forEach(function(id) {
                var sel = document.getElementById(id);
                if (!sel || sel.options.length > 0) return;
                names.forEach(function(name) {
                  var opt = document.createElement('option');
                  opt.value = name; opt.textContent = name;
                  sel.appendChild(opt);
                });
                // Project <select>s have no options until this point, so their saved value (see
                // the form-field persistence IIFE below) can only be applied here, not earlier.
                var saved = importFormFieldStore();
                if (saved[id] !== undefined) sel.value = saved[id];
              });
            }
            // Reloading the page does not stop a running PDF import job (see PdfImportJobActor /
            // #import-progress resume logic above), so the form fields that described that job
            // should not go blank either — persist every Import field across reloads.
            function importFormFieldStore(update) {
              var KEY = 'html-saurus-import-form';
              var data;
              try { data = JSON.parse(sessionStorage.getItem(KEY) || '{}'); } catch (e) { data = {}; }
              if (update) {
                data[update.id] = update.value;
                try { sessionStorage.setItem(KEY, JSON.stringify(data)); } catch (e) {}
              }
              return data;
            }
            (function () {
              var fieldIds = ['import-pdf-dest', 'import-pdf-title', 'import-pdf-backend',
                'import-pdf-pages-per-file', 'import-pdf-path',
                'import-pdf-bulk-dest', 'import-pdf-bulk-backend',
                'import-pdf-bulk-pages-per-file', 'import-pdf-bulk-path',
                'import-word-dest', 'import-word-title', 'import-word-path',
                'import-text-dest', 'import-text-title', 'import-text-path', 'import-text-pages-per-file',
                'import-web-dest', 'import-web-title', 'import-web-filename', 'import-web-url',
                'import-web-pages-per-file',
                'import-video-dest', 'import-video-title', 'import-video-filename', 'import-video-url'];
              var saved = importFormFieldStore();
              fieldIds.forEach(function(id) {
                var el = document.getElementById(id);
                if (!el) return;
                if (saved[id] !== undefined) el.value = saved[id];
                el.addEventListener(el.tagName === 'SELECT' ? 'change' : 'input',
                  function() { importFormFieldStore({id: id, value: el.value}); });
              });
              // The chapter checkboxes are saved by their checked state, not by a value.
              ['import-pdf-chapters', 'import-pdf-bulk-chapters'].forEach(function(id) {
                var box = document.getElementById(id);
                if (!box) return;
                if (saved[id] !== undefined) box.checked = saved[id] === true;
                box.addEventListener('change', function() {
                  importFormFieldStore({id: id, value: box.checked});
                });
              });
              // The project dropdowns save the same way, but restoring them happens inside
              // populateImportProjects() once their <option>s exist.
              importProjectSelectIds().forEach(function(id) {
                var el = document.getElementById(id);
                if (el) el.addEventListener('change', function() { importFormFieldStore({id: id, value: el.value}); });
              });
            })();
            function importField(id) {
              var el = document.getElementById(id);
              return el ? el.value.trim() : '';
            }
            async function startPdfImport() {
              const progress = document.getElementById('import-progress');
              const path = importField('import-pdf-path');
              if (!path) { progress.textContent = 'Give a PDF file path first.'; return; }
              const body = new URLSearchParams();
              body.set('path', path);
              body.set('project', importField('import-pdf-project'));
              body.set('destPath', importField('import-pdf-dest'));
              body.set('backend', importField('import-pdf-backend'));
              body.set('pagesPerFile', importField('import-pdf-pages-per-file'));
              const chaptersBox = document.getElementById('import-pdf-chapters');
              if (chaptersBox && chaptersBox.checked) body.set('splitChapters', 'true');
              const title = importField('import-pdf-title');
              if (title) body.set('title', title);
              progress.textContent = 'Starting...';
              try {
                // The Start button is deliberately left enabled: one import runs on an actor of its
                // own, so several can run at once and the point of starting one is to walk away and
                // start the next.
                const startResp = await fetch(BASE + '/api/import/pdf/start', {
                  method: 'POST', headers: {'Content-Type': 'application/x-www-form-urlencoded'}, body: body});
                const startJson = await startResp.json();
                if (!startResp.ok) {
                  progress.textContent = 'Error: ' + (startJson.error || 'unknown');
                  return;
                }
                progress.textContent = 'Started ' + startJson.totalPages + ' page(s). It is listed under Batch Job; queue another whenever you like.';
                const pathField = document.getElementById('import-pdf-path');
                if (pathField) pathField.value = '';
                refreshImportJobs();
              } catch (e) {
                progress.textContent = 'Error: ' + e.message;
              }
            }
            async function startPdfBulkImport() {
              const progress = document.getElementById('import-progress');
              const path = importField('import-pdf-bulk-path');
              if (!path) { progress.textContent = 'Give a PDF directory path first.'; return; }
              const body = new URLSearchParams();
              body.set('path', path);
              body.set('project', importField('import-pdf-bulk-project'));
              body.set('destPath', importField('import-pdf-bulk-dest'));
              body.set('backend', importField('import-pdf-bulk-backend'));
              body.set('pagesPerFile', importField('import-pdf-bulk-pages-per-file'));
              const bulkChaptersBox = document.getElementById('import-pdf-bulk-chapters');
              if (bulkChaptersBox && bulkChaptersBox.checked) body.set('splitChapters', 'true');
              progress.textContent = 'Starting...';
              try {
                const r = await fetch(BASE + '/api/import/pdf/bulk', {
                  method: 'POST', headers: {'Content-Type': 'application/x-www-form-urlencoded'}, body: body});
                const j = await r.json();
                if (!r.ok) { progress.textContent = 'Error: ' + (j.error || 'unknown'); return; }
                progress.textContent = 'Started ' + j.started + ' PDF(s). They are listed under Batch Job.'
                  + (j.skipped.length > 0 ? ' Skipped: ' + j.skipped.join(', ') : '');
                refreshImportJobs();
              } catch (e) {
                progress.textContent = 'Error: ' + e.message;
              }
            }
            // A PDF import counts real pages; a video import is one step whose phase text is the
            // only honest progress there is, so the two are worded differently.
            function importJobLine(j) {
              if (j.kind === 'build' || j.kind === 'update-all-projects') {
                if (j.state === 'running') return (j.phase || 'working') + '...';
                if (j.state === 'done') return j.message || 'Done.';
                if (j.state === 'stopped') return 'Stopped.';
                return 'Error: ' + (j.error || 'unknown');
              }
              if (j.kind === 'translate') {
                if (j.state === 'running') return 'Translating: ' + j.currentPage + ' / ' + j.totalPages + '...';
                if (j.state === 'done') return 'Done: ' + j.totalPages + ' block(s)' + (j.phase ? ' - ' + j.phase : '') + '.';
                if (j.state === 'stopped') return 'Stopped at ' + j.currentPage + ' / ' + j.totalPages
                  + '. Translated blocks are kept.';
                return 'Error: ' + (j.error || 'unknown');
              }
              if (j.kind === 'export') {
                if (j.state === 'running') return (j.phase || 'Working') + '...';
                if (j.state === 'done') return 'Done: ' + j.exportPages + ' page(s), ' + j.exportDocuments + ' document(s).'
                  + (j.exportWarning ? ' Warning: ' + j.exportWarning : '');
                if (j.state === 'stopped') return 'Stopped. No PDF was made.';
                return 'Error: ' + (j.error || 'unknown');
              }
              if (j.kind === 'video') {
                if (j.state === 'running') return (j.phase || 'Working') + '...';
                if (j.state === 'done') return 'Done: ' + (j.lastFile || 'transcript saved')
                  + (j.totalImages ? ' (' + j.totalImages + ' image(s))' : '');
                if (j.state === 'stopped') return 'Stopped. Nothing was written.';
                return 'Error: ' + (j.error || 'unknown');
              }
              if (j.state === 'running') {
                return 'OCR: page ' + j.currentPage + ' / ' + j.totalPages
                  + (j.lastFile ? ' \u2014 last wrote ' + j.lastFile : '') + '...';
              }
              if (j.state === 'done') {
                return 'Done: ' + j.totalPages + ' page(s), ' + j.totalImages + ' image(s).';
              }
              if (j.state === 'stopped') {
                return 'Stopped at page ' + j.currentPage + ' / ' + j.totalPages
                  + '. Already-written batches are kept.';
              }
              return 'Error: ' + (j.error || 'unknown');
            }
            function renderImportJobs(jobs) {
              const box = document.getElementById('import-jobs');
              if (!box) return false;
              box.innerHTML = '';
              let anyRunning = false;
              const empty = document.getElementById('batch-empty');
              if (empty) empty.hidden = jobs.length > 0;
              jobs.forEach(function (j) {
                if (j.state === 'running') anyRunning = true;
                const row = document.createElement('div');
                row.className = 'import-job';
                row.dataset.jobId = j.jobId;
                const name = document.createElement('span');
                name.className = 'import-job-label';
                name.textContent = j.label;
                const line = document.createElement('span');
                line.className = 'import-job-line';
                line.textContent = importJobLine(j);
                const isBuild = j.kind === 'build' || j.kind === 'update-all-projects';
                row.appendChild(name);
                row.appendChild(line);
                if (j.kind === 'export' && j.state === 'done') row.appendChild(exportDownloadLink(j));
                // A running build is not offered a Stop button: it is one call into the builder,
                // which never asks whether it should stop, so the button could only lie.
                // An export that is rebuilding the HTML cannot be stopped either: a rebuild stopped half way leaves a half-written site.
                const rebuildingForExport = j.kind === 'export' && j.state === 'running' && (!j.phase || j.phase === 'Building the HTML');
                if (!(isBuild && j.state === 'running') && !rebuildingForExport) {
                  const btn = document.createElement('button');
                  btn.className = 'btn';
                  btn.type = 'button';
                  btn.textContent = j.state === 'running' ? 'Stop' : 'Clear';
                  btn.addEventListener('click', function () {
                    btn.disabled = true;
                    const url = BASE + (j.state === 'running' ? '/api/import/stop' : '/api/import/clear');
                    fetch(url, {method: 'POST', headers: {'Content-Type': 'application/json'},
                                body: JSON.stringify({jobId: j.jobId})})
                      .then(refreshImportJobs).catch(refreshImportJobs);
                  });
                  row.appendChild(btn);
                }
                box.appendChild(row);
              });
              renderExportJobs(jobs.filter(function (j) { return j.kind === 'export'; }));
              // The count on the menu item is what makes a background import visible from any panel.
              const tab = document.getElementById('pane-option-batch');
              if (tab) {
                const running = jobs.filter(function (j) { return j.state === 'running'; }).length;
                tab.textContent = running > 0 ? 'Batch Job (' + running + ')' : 'Batch Job';
              }
              return anyRunning;
            }
            // Export tab (ExportToPdf_261119_oo01): pick a project and a directory under its docs/, and
            // make one PDF of every document under it. The job is listed here and in Batch Job.
            function exportDownloadLink(j) {
              const a = document.createElement('a');
              a.className = 'btn';
              a.textContent = 'Download';
              a.href = BASE + '/api/export/download?jobId=' + encodeURIComponent(j.jobId);
              a.setAttribute('download', j.exportFile || 'export.pdf');
              return a;
            }
            // The line beside Make PDF: what happened to the press, in red when it failed, so it is not missed.
            function showExportStatus(text, isError) {
              const status = document.getElementById('export-status');
              status.textContent = text;
              status.style.color = isError ? '#f38ba8' : '';
              status.style.fontWeight = isError ? '700' : '';
            }
            function renderExportJobs(jobs) {
              const box = document.getElementById('export-jobs');
              if (!box) return;
              box.innerHTML = '';
              jobs.forEach(function (j) {
                const row = document.createElement('div');
                row.className = 'import-job';
                row.dataset.jobId = j.jobId;
                const name = document.createElement('span');
                name.className = 'import-job-label';
                name.textContent = j.label;
                const line = document.createElement('span');
                line.className = 'import-job-line';
                line.textContent = importJobLine(j);
                row.appendChild(name);
                row.appendChild(line);
                if (j.state === 'error') line.style.color = '#f38ba8';
                if (j.state === 'done') row.appendChild(exportDownloadLink(j));
                box.appendChild(row);
              });
            }
            async function loadExportDirs() {
              const project = document.getElementById('export-project').value;
              const sel = document.getElementById('export-dir');
              sel.innerHTML = '';
              if (!project) return;
              const r = await fetch(BASE + '/api/export/dirs?project=' + encodeURIComponent(project));
              const j = await r.json();
              (j.dirs || []).forEach(function (d) {
                const opt = document.createElement('option');
                opt.value = d;
                // One select shows the depth by indentation: the last segment, two spaces per level above it.
                const segments = d.split('/');
                opt.textContent = d === '' ? '(whole project)'
                  : '  '.repeat(segments.length - 1) + segments[segments.length - 1];
                opt.title = d === '' ? 'docs/' : 'docs/' + d;
                sel.appendChild(opt);
              });
            }
            function populateExport() {
              const sel = document.getElementById('export-project');
              if (!sel || sel.options.length > 0) return;
              Array.prototype.forEach.call(document.querySelectorAll('.project-name a.project-link'), function (a) {
                const opt = document.createElement('option');
                opt.value = a.textContent; opt.textContent = a.textContent;
                sel.appendChild(opt);
              });
              sel.addEventListener('change', loadExportDirs);
              loadExportDirs();
            }
            (function () {
              const btn = document.getElementById('export-start');
              if (!btn) return;
              btn.addEventListener('click', async function () {
                btn.disabled = true;
                showExportStatus('Starting...', false);
                try {
                  const r = await fetch(BASE + '/api/export/pdf/start', {method: 'POST',
                    headers: {'Content-Type': 'application/json'},
                    body: JSON.stringify({project: document.getElementById('export-project').value,
                                          dir: document.getElementById('export-dir').value,
                                          orientation: document.getElementById('export-orientation').value})});
                  // The answer may not be JSON (a proxy's page, for one), so it is read as text first.
                  const text = await r.text();
                  let answer = null;
                  try { answer = JSON.parse(text); } catch (notJson) { answer = null; }
                  if (r.ok) showExportStatus('Started. Its progress is listed below.', false);
                  else showExportStatus('Could not start (HTTP ' + r.status + '): ' + (answer && answer.error ? answer.error : text.slice(0, 200)), true);
                } catch (e) {
                  showExportStatus('Could not start: ' + e + ' (no answer from the portal)', true);
                }
                btn.disabled = false;
                refreshImportJobs();
              });
              // The page may open on this tab (the last one used): fill it now.
              const panel = document.getElementById('tab-export');
              if (panel && !panel.hidden) { populateExport(); refreshImportJobs(); }
            })();
            var importJobsTimer = null;
            async function refreshImportJobs() {
              let jobs;
              try {
                const r = await fetch(BASE + '/api/import/jobs');
                jobs = await r.json();
              } catch (e) {
                return;   // the portal may be restarting; the next tick tries again
              }
              const anyRunning = renderImportJobs(jobs);
              if (importJobsTimer) { clearTimeout(importJobsTimer); importJobsTimer = null; }
              // Poll while something is running; otherwise stop, and let the next action refresh.
              if (anyRunning) importJobsTimer = setTimeout(refreshImportJobs, 2000);
            }
            async function startWordImport() {
              const progress = document.getElementById('import-progress');
              const btn = document.getElementById('import-word-start');
              const path = importField('import-word-path');
              if (!path) { progress.textContent = 'Give a .docx file path first.'; return; }
              const body = new URLSearchParams();
              body.set('path', path);
              body.set('project', importField('import-word-project'));
              body.set('destPath', importField('import-word-dest'));
              const title = importField('import-word-title');
              if (title) body.set('title', title);
              btn.disabled = true;
              progress.textContent = 'Converting...';
              try {
                const r = await fetch(BASE + '/api/import/word', {
                  method: 'POST', headers: {'Content-Type': 'application/x-www-form-urlencoded'}, body: body});
                const j = await r.json();
                progress.textContent = r.ok
                  ? ('Done: ' + j.file + ' (' + j.images + ' image(s))')
                  : ('Error: ' + (j.error || 'unknown'));
              } catch (e) {
                progress.textContent = 'Error: ' + e.message;
              }
              btn.disabled = false;
            }
            async function startTextImport() {
              const progress = document.getElementById('import-progress');
              const btn = document.getElementById('import-text-start');
              const path = importField('import-text-path');
              if (!path) { progress.textContent = 'Give a text file path first.'; return; }
              const body = new URLSearchParams();
              body.set('path', path);
              body.set('project', importField('import-text-project'));
              body.set('destPath', importField('import-text-dest'));
              body.set('pagesPerFile', importField('import-text-pages-per-file'));
              const title = importField('import-text-title');
              if (title) body.set('title', title);
              btn.disabled = true;
              progress.textContent = 'Converting...';
              try {
                const r = await fetch(BASE + '/api/import/text', {
                  method: 'POST', headers: {'Content-Type': 'application/x-www-form-urlencoded'}, body: body});
                const j = await r.json();
                progress.textContent = r.ok ? ('Done: ' + j.file + ' (' + j.files + ' file(s))') : ('Error: ' + (j.error || 'unknown'));
              } catch (e) {
                progress.textContent = 'Error: ' + e.message;
              }
              btn.disabled = false;
            }
            async function startWebImport() {
              const progress = document.getElementById('import-progress');
              const btn = document.getElementById('import-web-start');
              const url = importField('import-web-url');
              if (!url) { progress.textContent = 'Give a page URL first.'; return; }
              const body = new URLSearchParams();
              body.set('url', url);
              body.set('project', importField('import-web-project'));
              body.set('destPath', importField('import-web-dest'));
              body.set('pagesPerFile', importField('import-web-pages-per-file'));
              const title = importField('import-web-title');
              if (title) body.set('title', title);
              const filename = importField('import-web-filename');
              if (filename) body.set('filename', filename);
              btn.disabled = true;
              progress.textContent = 'Fetching...';
              try {
                const r = await fetch(BASE + '/api/import/web', {
                  method: 'POST', headers: {'Content-Type': 'application/x-www-form-urlencoded'}, body: body});
                const j = await r.json();
                progress.textContent = r.ok
                  ? ('Done: ' + j.file + ' (' + j.files + ' file(s), ' + j.images + ' image(s))')
                  : ('Error: ' + (j.error || 'unknown'));
              } catch (e) {
                progress.textContent = 'Error: ' + e.message;
              }
              btn.disabled = false;
            }
            async function startVideoImport() {
              const progress = document.getElementById('import-progress');
              const url = importField('import-video-url');
              if (!url) { progress.textContent = 'Give a video URL first.'; return; }
              const body = new URLSearchParams();
              body.set('url', url);
              body.set('project', importField('import-video-project'));
              body.set('destPath', importField('import-video-dest'));
              const title = importField('import-video-title');
              if (title) body.set('title', title);
              const filename = importField('import-video-filename');
              if (filename) body.set('filename', filename);
              progress.textContent = 'Starting...';
              try {
                // Like the PDF import, the Start button stays enabled: the job is the server's, so
                // queueing another does not wait for this one.
                const r = await fetch(BASE + '/api/import/video/start', {
                  method: 'POST', headers: {'Content-Type': 'application/x-www-form-urlencoded'}, body: body});
                const j = await r.json();
                if (!r.ok) { progress.textContent = 'Error: ' + (j.error || 'unknown'); return; }
                progress.textContent = 'Transcribing. It is listed under Batch Job; queue another whenever you like.';
                const urlField = document.getElementById('import-video-url');
                if (urlField) urlField.value = '';
                refreshImportJobs();
              } catch (e) {
                progress.textContent = 'Error: ' + e.message;
              }
            }
            (function () {
              var pdfBtn = document.getElementById('import-pdf-start');
              if (pdfBtn) pdfBtn.addEventListener('click', startPdfImport);
              var pdfBulkBtn = document.getElementById('import-pdf-bulk-start');
              if (pdfBulkBtn) pdfBulkBtn.addEventListener('click', startPdfBulkImport);
              var wordBtn = document.getElementById('import-word-start');
              if (wordBtn) wordBtn.addEventListener('click', startWordImport);
              var textBtn = document.getElementById('import-text-start');
              if (textBtn) textBtn.addEventListener('click', startTextImport);
              var webBtn = document.getElementById('import-web-start');
              if (webBtn) webBtn.addEventListener('click', startWebImport);
              var videoBtn = document.getElementById('import-video-start');
              if (videoBtn) videoBtn.addEventListener('click', startVideoImport);
              // Nothing to resume: the jobs are the server's, so listing them is enough. A reload
              // shows whatever is running, including imports this browser never started.
              if (pdfBtn) refreshImportJobs();
            })();
            async function doUpdateAllProjects(btn) {
              const status = document.getElementById('update-all-projects-status');
              const label = btn.textContent;
              btn.disabled = true;
              btn.textContent = 'Updating...';
              status.textContent = '';
              status.style.color = 'var(--text-secondary)';
              try {
                // Started, then polled: a rescan followed by HTML, index and embedding over every
                // project runs for tens of minutes, which no held request survives. The job says
                // which project and which stage it is on.
                const started = await fetch(BASE + '/api/update-all-projects-async', {method: 'POST'});
                const s0 = await started.json();
                refreshImportJobs();   // it is a Batch Job: show it there now
                let j = s0;
                while (j.state === 'running') {
                  status.textContent = buildProgress(j);
                  await new Promise(res => setTimeout(res, 1500));
                  const r2 = await fetch(BASE + '/api/build-status?jobId=' + encodeURIComponent(s0.jobId));
                  j = await r2.json();
                }
                if (j.state === 'done') {
                  status.textContent = j.message + ' (' + Math.round(j.ms / 1000) + 's)';
                  status.style.color = 'var(--accent-green)';
                  // The rescan can register a project this page never drew, or drop one it still
                  // shows. Reload only then, so that an ordinary update leaves the page — and
                  // whatever the doc pane is showing — as it was. Counting the rows would miss the
                  // case of one project added and another dropped in the same run.
                  if (j.listChanged) {
                    setTimeout(() => location.reload(), 1500);
                  }
                } else {
                  status.textContent = 'Error: ' + (j.message || 'unknown');
                  status.style.color = '#e06060';
                }
              } catch (e) {
                status.textContent = 'Error: ' + e.message;
                status.style.color = '#e06060';
              }
              btn.disabled = false;
              btn.textContent = label;
            }
            </script>
            """);
        // Always-on portal script (runs in every mode): sidebar collapse/expand and
        // loading a selected project (or search result) into the right-pane iframe
        // instead of a new browser tab, so the whole portal lives in a single tab.
        sb.append("""
            <script>
            (function() {
              var body = document.body;
              if (localStorage.getItem('portal-sidebar-collapsed') === '1') {
                body.classList.add('sidebar-collapsed');
              }
              var toggle = document.getElementById('sidebar-toggle');
              if (toggle) {
                toggle.addEventListener('click', function() {
                  body.classList.toggle('sidebar-collapsed');
                  localStorage.setItem('portal-sidebar-collapsed',
                    body.classList.contains('sidebar-collapsed') ? '1' : '0');
                });
              }
              var frame = document.getElementById('doc-frame');
              var placeholder = document.getElementById('doc-placeholder');
              // The right-pane state lives in the URL hash (e.g. #/doc_x/010/page.html), so a hard
              // reload restores the exact page - including pages reached by navigating INSIDE the
              // iframe (mirrored by the load handler below). Bookmarking and back/forward also work.
              // The state kept here (hash, recent list) holds paths below the base path, so it means the same under any prefix.
              function unbase(p) { return BASE && p.indexOf(BASE + '/') === 0 ? p.slice(BASE.length) : p; }
              function frameLoc() {
                try {
                  var w = frame.contentWindow;
                  if (!w || w.location.protocol.indexOf('http') !== 0) return null;
                  return unbase(w.location.pathname) + w.location.search;
                } catch (e) { return null; }
              }
              function showInFrame(url) {
                if (placeholder) placeholder.style.display = url ? 'none' : '';
                if (!frame) return;
                if (!url) { frame.setAttribute('src', 'about:blank'); return; }
                // Only (re)load when the iframe is not already on this URL, so mirroring in-iframe
                // navigation into the hash never triggers a reload loop.
                if (frameLoc() !== url) frame.setAttribute('src', BASE + url);
              }
              function applyHash() {
                showInFrame(location.hash ? location.hash.slice(1) : '');
              }
              window.addEventListener('hashchange', applyHash);
              // Recently-viewed doc pages, newest first, capped at 20 (URL + page title).
              var RECENT_KEY = 'portal-recent';
              function readRecent() {
                try { return JSON.parse(localStorage.getItem(RECENT_KEY) || '[]'); } catch (e) { return []; }
              }
              function recordRecent(url, title) {
                if (!url) return;
                var seg = url.split('?')[0].split('/')[1] || '';
                // Track project doc pages only, not the search / related / api routes.
                if (seg === 'search' || seg === 'find-related' || seg === 'related' ||
                    seg === 'related-semantic' || seg === 'search-semantic' ||
                    seg === 'api') return;
                var list = readRecent().filter(function(it) { return it.url !== url; });
                list.unshift({ url: url, title: (title || url) });
                if (list.length > 20) list = list.slice(0, 20);
                try { localStorage.setItem(RECENT_KEY, JSON.stringify(list)); } catch (e) {}
              }
              // Mirror navigation that happens inside the iframe into the hash (without adding a
              // history entry) and record it in the recent list.
              if (frame) {
                frame.addEventListener('load', function() {
                  var loc = frameLoc();
                  if (!loc) return;
                  if (('#' + loc) !== location.hash) history.replaceState(null, '', '#' + loc);
                  var title = '';
                  try { title = frame.contentWindow.document.title || ''; } catch (e) {}
                  recordRecent(loc, title);
                });
              }
              // loadInFrame records the selection in the hash; applyHash() does the actual load.
              window.loadInFrame = function(url) {
                if (location.hash.slice(1) === url) applyHash();
                else location.hash = url;
              };
              var sidebar = document.getElementById('portal-sidebar');
              // Restore a previously dragged sidebar width.
              var savedWidth = localStorage.getItem('portal-sidebar-width');
              if (sidebar && savedWidth) sidebar.style.width = savedWidth + 'px';
              // Drag the splitter to move the boundary between the two panes.
              var splitter = document.getElementById('pane-splitter');
              if (splitter && sidebar) {
                splitter.addEventListener('mousedown', function(e) {
                  e.preventDefault();
                  body.classList.add('pane-dragging');
                  var startX = e.clientX;
                  var startW = sidebar.getBoundingClientRect().width;
                  function onMove(ev) {
                    var w = startW + (ev.clientX - startX);
                    w = Math.max(220, Math.min(w, window.innerWidth - 200));
                    sidebar.style.width = w + 'px';
                  }
                  function onUp() {
                    body.classList.remove('pane-dragging');
                    document.removeEventListener('mousemove', onMove);
                    document.removeEventListener('mouseup', onUp);
                    localStorage.setItem('portal-sidebar-width',
                      Math.round(sidebar.getBoundingClientRect().width));
                  }
                  document.addEventListener('mousemove', onMove);
                  document.addEventListener('mouseup', onUp);
                });
              }
              if (sidebar) {
                sidebar.addEventListener('click', function(e) {
                  var a = e.target.closest ? e.target.closest('a.project-link') : null;
                  if (!a) return;
                  // Let modifier / non-left / middle clicks fall through to the browser
                  // so right-click and Ctrl/Cmd-click can still open a real new tab.
                  if (e.defaultPrevented || e.button !== 0 ||
                      e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
                  e.preventDefault();
                  loadInFrame(unbase(a.getAttribute('href')));
                });
              }
              // Recently-viewed dropdown in the header.
              var recentBtn = document.getElementById('recent-btn');
              var recentDd = document.getElementById('recent-dd');
              var recentMenu = document.getElementById('recent-menu');
              if (recentBtn && recentDd && recentMenu) {
                function renderRecentMenu() {
                  var list = readRecent();
                  recentMenu.replaceChildren();
                  if (!list.length) {
                    var d = document.createElement('div');
                    d.className = 'recent-empty';
                    d.textContent = 'No recent pages';
                    recentMenu.appendChild(d);
                    return;
                  }
                  list.forEach(function(it) {
                    var a = document.createElement('a');
                    a.href = BASE + it.url;
                    // Prefix the entry with its Docusaurus project name (first URL path
                    // segment, e.g. "doc_SCIVICS002"): "<project> : <title>". Derived from the
                    // URL at render time so pre-existing entries without a stored project work too.
                    var proj = it.url.split('?')[0].split('/')[1] || '';
                    var label = proj ? (proj + ' : ' + it.title) : it.title;
                    a.textContent = label;
                    a.title = label;
                    a.addEventListener('click', function(e) {
                      if (e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
                      e.preventDefault();
                      loadInFrame(it.url);
                      recentDd.classList.remove('open');
                    });
                    recentMenu.appendChild(a);
                  });
                }
                recentBtn.addEventListener('click', function(e) {
                  e.stopPropagation();
                  if (!recentDd.classList.contains('open')) renderRecentMenu();
                  recentDd.classList.toggle('open');
                });
                document.addEventListener('click', function() {
                  recentDd.classList.remove('open');
                });
              }
              // On load (including a hard reload), restore the selection from the URL hash.
              applyHash();
            })();
            </script>
            """);
        sb.append("</body>\n</html>\n");

        respond(ex, 200, "text/html; charset=UTF-8", HttpUtils.injectResponsive(sb.toString()));
    }

    // ---- Search results page (SSR) ------------------------------

    /** Number of search results displayed per page. */
    private static final int PAGE_SIZE = 20;

    /**
     * Handles {@code GET /search?q=...&page=N} requests. Performs a cross-project search
     * and renders the results as a server-side rendered HTML page with pagination.
     */
    private void handleSearchPage(HttpExchange ex) throws IOException {
        String q = queryParam(ex, "q");
        String lang = queryParam(ex, "lang");
        if (lang.isBlank()) lang = "ja";
        String pageStr = queryParam(ex, "page");
        int page = 1;
        try { if (!pageStr.isBlank()) page = Math.max(1, Integer.parseInt(pageStr)); }
        catch (NumberFormatException ignored) {}

        final String finalLang = lang;
        String scopesParam = queryParam(ex, "scopes");
        org.apache.lucene.search.Query scopeFilter;
        try {
            scopeFilter = scopeFilter(scopeIds(scopesParam));
        } catch (Exception e) {
            respond(ex, 500, "text/plain", "The search scopes cannot be used: " + e.getMessage());
            return;
        }
        List<Map<String, String>> allHits = q.isBlank() ? List.of() : globalSearch(q, scopeFilter);
        int total = allHits.size();
        int totalPages = Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE);
        page = Math.min(page, totalPages);
        int from = (page - 1) * PAGE_SIZE;
        int to = Math.min(from + PAGE_SIZE, total);
        List<Map<String, String>> hits = allHits.subList(from, to);

        var sb = new StringBuilder();
        sb.append("""
            <!DOCTYPE html>
            <html lang="ja">
            <head>
              <meta charset="UTF-8">
              <meta name="viewport" content="width=device-width, initial-scale=1.0">
              <title>Search: %s</title>
              <link rel="icon" type="image/png" href="data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAACAAAAAgCAYAAABzenr0AAABhmlDQ1BJQ0MgcHJvZmlsZQAAKJF9kb1Lw1AUxU9TpSIVBwuKOGSoulgEFXGsVShChVArtOpg8tIPoUlDkuLiKLgWHPxYrDq4OOvq4CoIgh8g/gHipOgiJd6XFFrEeOHxfpx3z+G9+wChXmaa1REHNN0208mEmM2tiKFXBBBCP8YxKjPLmJWkFHzr6566qe5iPMu/78/qUfMWAwIicZwZpk28Tjy9aRuc94kjrCSrxOfEYyZdkPiR64rHb5yLLgs8M2Jm0nPEEWKx2MZKG7OSqRFPEUdVTad8IeuxynmLs1ausuY9+QvDeX15ieu0hpDEAhYhQYSCKjZQho0Y7TopFtJ0nvDxD7p+iVwKuTbAyDGPCjTIrh/8D37P1ipMTnhJ4QTQ+eI4H8NAaBdo1Bzn+9hxGidA8Bm40lv+Sh2Y+SS91tKiR0DvNnBx3dKUPeByBxh4MmRTdqUgLaFQAN7P6JtyQN8t0L3qza15jtMHIEOzSt0AB4fASJGy13ze3dU+t397mvP7AcbGcsiTQsldAAAABmJLR0QA/wD/AP+gvaeTAAAACXBIWXMAAAsTAAALEwEAmpwYAAAAB3RJTUUH6gEHFzIFX8+WRgAAABl0RVh0Q29tbWVudABDcmVhdGVkIHdpdGggR0lNUFeBDhcAAATTSURBVFjDxZfNjiRHFYW/cyOyut24Zc9gPBYW5glY8Qps2PGm3ltixQuw9gKQkYwAMQis8UxlZtzD4kZWVyPBjHszJZWUmVWlOHH+bpQy07zHV/CeX/0pP3r5Ovn21QCBZBDz7UfPJCOBAUVdH89ftBMfxfI0AF/+YeWPrwfqQBg1QzfREjUTARFJhGlRi0ck0Uxr0GQ+753f3P3kaRK82QELJ5DCBifYwinSkBa2SMCG9PzcxciGny6BE5xCMhYoVVTnlCLNcRkCh5ADZ2JBqgA93YRDkCBPgS9s1FtZz9MHG8yd68KM/Q4m/Nv3gz+9GmWqMMgo4M//fsPLzcRS2qtTPmgmmokOmn64XYKPb3rtOEHSRa63AvjttxtfvxnQymjRykhff3fm1W7UTZwgFmgtoZfh2gQVLekb3C8f0oBEtADb78bAusM2RLMJhBWgJPeSwQEM44CU0KC84BI5JTJNTkN0Q2apxrswkAljB7pguOhDxJj3USAkk4KQyVGLhUBRXvA0YFISdgeFfgLYE77b8mFlFT+vzoPX50Eb0LppCa2ZdU3WLVFCJCiTsLmJqN+m8KhNOmojHPSnZwquYvjVNyu/++dOHFp303ry+798z8tZOHEyywL9lHzz95V1JCygG9Bi+pK8eHbHB3edHK74ZUngFAjGVUydVxL867XJvaIS6KABDzF2VVZDZEDukHs9l6oJI8QewbYmt7e1mHMaLSv4FnhKpUrxA4AcsO+VtARaFXYttAlT3T5UwHIHb6oWCeNWVHuIHBBTew4DZjWOszyTRxsdAMYO2wqti1Z7B8RYa6FC6+LGJkeZLXZQE949E1HpyEiIWUj5UMHiaMv/iuHYzHqumFRESo6xidzmPUJUEnKrRbM9gDhAeZRcDl9M6KzYZU5vmLnQBOBR2u6XD4uJ3GCs5YuUGTNq3sFbbelIVITQ0ARQ/Z9hNOYGZgviY4N67IH1DIuFD240AWxgTKOMNJgRG0V5bpXtbHWvPOaCZw7LGw5QPEzGvGYgN9jX0qVP+qGSkducWpey0WVHXHlAE0ANqWNQJbaJFFE61lAy9EcM7Fw8kIbFIMS+wlh9yEVTRez5z2/YzzvqRj2JG4jFfP7jzrP7jhaqSxajSH79ycLSyheaTPzsg/5Ygm3lQr9mF4zVjO3SCmhmuN00bu8bcaqJ2BcTJ/P8+YnPPjrNwVWnn97NL1+cqiX/15nQA/btwZnOomtsBUIuSJrjWKoOsOo3Q+WPHMIuoatyXe33tkNp7mY7l655cCCTG3iDMYvIV4dKohpyIIis7+8lZ1Dl5TkN3wrAA7azr04qk+6cPTDvwWQTe0DXLKYA75Chiuc8bymqAFqqvPN/AeywrxW32mJJ8NMvbvl0XWgLLDfQT6bfQD/Vuy0QHdocRr/65JZfPLudLFXjfdiD/lYAyTSbZg3XdT81bn/UWOZiy1x8uTHLqRbvS03J5WQ+u1/44r7/8D8m3mA/zxRc9cBRmT6+WE5EKqB9eiCOHVtP+2fkFNt5HpdyygBcleIVO74M7IPqfTsOm08E8PEdjHMtNEJElH4xzwB7QDTXeSBgNGitpmhrdfzKATc/fH2UmT6fzV//kVe78uS0gGg24IO5Hl9L1W6f3jVCTwDwPv8d/weaTSqA/w1bXgAAAABJRU5ErkJggg==">
              <style>
                * { box-sizing: border-box; margin: 0; padding: 0; }
                body { font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif;
                       background: #f6f7f8; min-height: 100vh; }
                header { background: #1c1e21; color: #fff; padding: 1rem 2rem;
                         display: flex; align-items: center; gap: 1.5rem; }
                header a.home { color: #fff; text-decoration: none; font-weight: 700; font-size: 1.1rem;
                                white-space: nowrap; }
                header a.home:hover { color: #aaa; }
                main { max-width: 860px; margin: 2rem auto; padding: 0 1.5rem; }
                .result-count { color: #666; font-size: 0.875rem; margin-bottom: 1.5rem; }
                .result-count strong { color: #1c1e21; }
                .result { background: #fff; border: 1px solid #e3e4e5; border-radius: 8px;
                          padding: 1rem 1.25rem; margin-bottom: 0.75rem;
                          text-decoration: none; display: block; color: inherit;
                          transition: box-shadow 0.15s, border-color 0.15s; }
                .result:hover { box-shadow: 0 3px 10px rgba(0,0,0,0.08); border-color: #2e8555; }
                .result-project { font-size: 0.72rem; font-weight: 700; color: #2e8555;
                                  text-transform: uppercase; letter-spacing: 0.05em; }
                .result-title { font-size: 1rem; font-weight: 600; color: #1c1e21; margin: 0.2rem 0; }
                .result-breadcrumb { font-size: 0.75rem; color: #2e8555; margin-bottom: 0.3rem; }
                .result-summary { font-size: 0.82rem; color: #666; line-height: 1.5; }
                .no-results { color: #888; text-align: center; padding: 3rem; }
                .pager { margin-top: 2rem; display: flex; gap: 0.4rem; flex-wrap: wrap; align-items: center; }
                .pager a { padding: 0.3rem 0.7rem; border: 1px solid #ddd; border-radius: 4px;
                           text-decoration: none; color: #2e8555; font-size: 0.875rem; }
                .pager a:hover { background: #e8f4ee; border-color: #2e8555; }
                .pager-cur { padding: 0.3rem 0.7rem; border: 1px solid #2e8555; border-radius: 4px;
                             background: #2e8555; color: #fff; font-size: 0.875rem; font-weight: 600; }
              </style>
            </head>
            <body>
            <header>
              <a class="home" href="YADOC_BASE_PATH/" target="_top">Documentation Portal</a>
            </header>
            <main>
            """.formatted(escHtml(q)).replace("YADOC_BASE_PATH", base.prefix()));
        sb.append(RelatedDocsView.searchWidgetBlock(q, "fulltext", true, scopesParam));

        if (q.isBlank()) {
            sb.append("<p class=\"no-results\">Please enter a search query.</p>\n");
        } else {
            sb.append("<p class=\"result-count\"><strong>").append(total)
              .append("</strong> result(s) for &ldquo;").append(escHtml(q)).append("&rdquo;");
            String narrowedTo = scopeLabel(scopesParam);
            if (!narrowedTo.isBlank())
                sb.append(" &mdash; ").append(escHtml(narrowedTo));
            if (totalPages > 1)
                sb.append(" &mdash; page ").append(page).append(" / ").append(totalPages);
            sb.append("</p>\n");
            if (total == 0) {
                sb.append("<p class=\"no-results\">No results found.</p>\n");
            } else {
                for (var hit : hits) {
                    String href = base.url("/" + hit.get("project") + hit.get("pagePath"));
                    sb.append("<a class=\"result\" href=\"").append(escHtml(href)).append("\">\n");
                    sb.append("  <div class=\"result-project\">").append(escHtml(hit.get("project"))).append("</div>\n");
                    sb.append("  <div class=\"result-title\">").append(escHtml(hit.get("title"))).append("</div>\n");
                    sb.append("  <div class=\"result-breadcrumb\">").append(escHtml(pathToBreadcrumb(hit.get("pagePath")))).append("</div>\n");
                    sb.append("  <div class=\"result-summary\">").append(escHtml(hit.get("summary"))).append("</div>\n");
                    sb.append("</a>\n");
                }
                // Pager
                if (totalPages > 1) {
                    sb.append("<div class=\"pager\">");
                    String qEnc = java.net.URLEncoder.encode(q, java.nio.charset.StandardCharsets.UTF_8);
                    String langParam = "&lang=" + java.net.URLEncoder.encode(finalLang, java.nio.charset.StandardCharsets.UTF_8)
                            + (scopesParam.isBlank() ? "" : "&scopes=" + java.net.URLEncoder.encode(scopesParam, java.nio.charset.StandardCharsets.UTF_8));
                    if (page > 1)
                        sb.append("<a href=\"").append(base.url("/search")).append("?q=").append(qEnc).append(langParam).append("&page=").append(page - 1).append("\">&laquo; Prev</a> ");
                    for (int p = 1; p <= totalPages; p++) {
                        if (p == page)
                            sb.append("<span class=\"pager-cur\">").append(p).append("</span> ");
                        else
                            sb.append("<a href=\"").append(base.url("/search")).append("?q=").append(qEnc).append(langParam).append("&page=").append(p).append("\">").append(p).append("</a> ");
                    }
                    if (page < totalPages)
                        sb.append("<a href=\"").append(base.url("/search")).append("?q=").append(qEnc).append(langParam).append("&page=").append(page + 1).append("\">Next &raquo;</a>");
                    sb.append("</div>\n");
                }
            }
        }
        sb.append("</main>\n");
        sb.append(RelatedDocsView.searchWidgetScript(base));
        sb.append("</body>\n</html>\n");
        respond(ex, 200, "text/html; charset=UTF-8", HttpUtils.injectResponsive(sb.toString()));
    }

    // ---- Search scopes ------------------------------------------

    /** The server-side file that holds the search scopes. */
    private Path scopesFile() {
        return worksDir.resolve(".html-saurus").resolve("search-scopes.json");
    }

    /** The analyzer a scope query is parsed with, before {@code path_idx} is made one term. */
    private static org.apache.lucene.analysis.Analyzer scopeBase() {
        return new JapaneseAnalyzer();
    }

    /** The ids in a comma-separated {@code scopes} parameter. */
    private static List<String> scopeIds(String csv) {
        List<String> ids = new ArrayList<>();
        if (csv != null) {
            for (String id : csv.split(",")) {
                if (!id.isBlank()) ids.add(id.strip());
            }
        }
        return ids;
    }

    /**
     * The query that selects the pages the chosen scopes leave to search in ({@link SearchScopes#filter}).
     *
     * @return the filter, or {@code null} when no scope is chosen: every page
     */
    private org.apache.lucene.search.Query scopeFilter(List<String> ids) throws Exception {
        if (ids.isEmpty()) return null;
        return SearchScopesStore.call(scopesStore, SearchScopesStore::read).filter(ids, scopeBase());
    }

    /** What the chosen scopes narrow a search to, for the line of a result list that says so; "" for no narrowing. */
    private String scopeLabel(String scopesParam) {
        List<String> ids = scopeIds(scopesParam);
        try {
            return SearchScopesStore.call(scopesStore, SearchScopesStore::read).describe(ids);
        } catch (Exception e) {
            return "in " + String.join(", ", ids);
        }
    }

    /** The served path ({@code /project/page/}) of every page the filter selects, across all projects and locales. */
    private Set<String> allowedPaths(org.apache.lucene.search.Query filter) throws IOException {
        Set<String> paths = new HashSet<>();
        for (var entry : searchers.entrySet()) {
            ActorRef<LuceneSearcher> sRef = entry.getValue();
            if (!sRef.ask(LuceneSearcher::isAvailable).join()) continue;
            DirectoryReader reader = sRef.ask(s -> {
                try { return s.getReader(); } catch (IOException e) { throw new RuntimeException(e); }
            }).join();
            String key = entry.getKey();
            String project = key.contains(":") ? key.substring(0, key.indexOf(':')) : key;
            var searcher = new IndexSearcher(reader);
            var stored = searcher.storedFields();
            for (var sd : searcher.search(filter, Math.max(1, reader.maxDoc())).scoreDocs) {
                String page = stored.document(sd.doc).get("path");
                if (page != null) paths.add("/" + project + page);
            }
        }
        return paths;
    }

    /**
     * {@code /api/search-scopes}: {@code GET} lists the scopes, {@code POST {"name","query"}} adds one,
     * {@code DELETE ?id=} removes one. Each answers with the scopes as they are afterwards.
     */
    private void handleSearchScopes(HttpExchange ex) throws IOException {
        try {
            SearchScopes scopes;
            switch (ex.getRequestMethod().toUpperCase(Locale.ROOT)) {
                case "GET" -> scopes = SearchScopesStore.call(scopesStore, SearchScopesStore::read);
                case "POST" -> {
                    Map<String, Object> body = McpJsonParser.parseObject(
                            new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    String name = textOf(body.get("name"));
                    String query = textOf(body.get("query"));
                    scopes = SearchScopesStore.call(scopesStore, store -> store.change(c -> c.add(name, query, scopeBase())));
                }
                case "DELETE" -> {
                    String id = queryParam(ex, "id");
                    scopes = SearchScopesStore.call(scopesStore, store -> store.change(c -> c.remove(id)));
                }
                default -> {
                    respond(ex, 405, "text/plain", "Method Not Allowed");
                    return;
                }
            }
            RelatedDocsView.writeJsonText(ex, scopes.toJson());
        } catch (org.apache.lucene.queryparser.classic.ParseException | IllegalArgumentException e) {
            respond(ex, 400, "application/json; charset=UTF-8", "{\"error\":" + jsonStr(String.valueOf(e.getMessage())) + "}");
        } catch (Exception e) {
            respond(ex, 500, "application/json; charset=UTF-8", "{\"error\":" + jsonStr(String.valueOf(e.getMessage())) + "}");
        }
    }

    private static String textOf(Object value) {
        return value instanceof String s ? s : "";
    }

    // ---- Cross-project search -----------------------------------

    /**
     * Handles {@code GET /api/search?q=...} requests. Returns cross-project search results
     * as a JSON array with CORS headers for client-side consumption.
     */
    private void handleGlobalSearch(HttpExchange ex) throws IOException {
        String q = queryParam(ex, "q");
        String lang = queryParam(ex, "lang");
        if (lang.isBlank()) lang = "ja";
        String json;
        try {
            json = searchJson(q, scopeFilter(scopeIds(queryParam(ex, "scopes"))));
        } catch (Exception e) {
            respond(ex, 500, "text/plain", "The search scopes cannot be used: " + e.getMessage());
            return;
        }
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.getResponseHeaders().set("X-Frame-Options", "DENY");
        ex.sendResponseHeaders(200, body.length);
        try (var out = ex.getResponseBody()) { out.write(body); }
    }

    /**
     * Opens this portal's node: the gateway {@value PortalNode#GATEWAY} at the root of the tree, and the receiver on
     * 127.0.0.1 at the actor port. A portal without an actor port (HTTP port 0), or one whose actor port is taken,
     * runs on without the node: the pages and the HTTP API do not depend on it.
     *
     * @return whether the node is open
     */
    private boolean openNode() {
        var me = searcherSystem.getMyNode();
        if (me.getPort() <= 0) return false;
        try {
            PortalNode.open(searcherSystem, new PortalGateway(this), chatAsk, PortalNode.BIND);
            System.out.println("Node " + me.getNodeId() + " takes messages on " + PortalNode.BIND + ":" + me.getPort()
                    + "; other nodes may call " + PortalNode.GATEWAY + " " + PortalNode.ACTIONS);
            return true;
        } catch (IOException e) {
            System.err.println("Node " + me.getNodeId() + " could not listen on " + PortalNode.BIND + ":" + me.getPort()
                    + " (" + e.getMessage() + "); other nodes cannot reach this portal");
            return false;
        }
    }

    // ---- The reads another node may ask for (ActorNodesForWorkspaceAndPortal_261118_oo01) ----
    // The HTTP handlers and the node's gateway (PortalGateway) answer from these same methods, so the
    // two cannot answer differently.

    /** Full-text search across every project, as {@code GET /api/search} answers it. */
    @Override
    public String searchJson(String q) {
        return searchJson(q, null);
    }

    /** As {@link #searchJson(String)}, narrowed to the pages {@code scopeFilter} selects; every page when it is null. */
    private String searchJson(String q, org.apache.lucene.search.Query scopeFilter) {
        var sb = new StringBuilder("[");
        boolean first = true;
        for (var hit : globalSearch(q == null ? "" : q, scopeFilter)) {
            if (!first) sb.append(",");
            first = false;
            sb.append("{")
              .append("\"id\":").append(jsonStr(hit.get("id"))).append(",")
              .append("\"title\":").append(jsonStr(hit.get("title"))).append(",")
              .append("\"project\":").append(jsonStr(hit.get("project"))).append(",")
              .append("\"pagePath\":").append(jsonStr(hit.get("pagePath"))).append(",")
              .append("\"path\":").append(jsonStr(hit.get("path"))).append(",")
              .append("\"srcPath\":").append(jsonStr(hit.get("srcPath"))).append(",")
              .append("\"summary\":").append(jsonStr(hit.get("summary")))
              .append("}");
        }
        return sb.append("]").toString();
    }

    /** Query-to-document semantic search, as {@code GET /api/search-semantic} answers it. */
    @Override
    public String searchSemanticJson(String q) {
        return RelatedDocsView.hitsJson(semanticSearch(q == null ? "" : q));
    }

    /** Documents like {@code text}, as {@code POST /api/find-related} answers it. */
    @Override
    public String findRelatedJson(String text) {
        List<Map<String, String>> hits;
        try {
            hits = moreLikeThisAllLocales(text == null ? "" : text.strip(), "");
        } catch (Exception e) {
            System.err.println("find-related error: " + e.getMessage());
            hits = List.of();
        }
        return RelatedDocsView.hitsJson(hits);
    }

    /**
     * The reference edges of a document, as {@code GET /api/prerequisites} ({@code forward}) or
     * {@code GET /api/prerequisite-of} ({@code backward}) answer them; empty when {@code id} resolves to no document.
     */
    @Override
    public java.util.Optional<String> referencesJson(String id, boolean forward) {
        Map<String, String> self = id == null || id.isBlank() ? null : resolveDocRef(id);
        if (self == null) return java.util.Optional.empty();
        List<Map<String, String>> hits = forward
                ? prerequisitesFor(self.getOrDefault("srcPath", ""))
                : prerequisiteOfIndexNow().getOrDefault(self.getOrDefault("id", ""), List.of());
        return java.util.Optional.of(RelatedDocsView.hitsJson(hits));
    }

    /**
     * The Markdown of one document this portal serves, as it is on disk: {@code path} is relative to the works
     * directory, as {@code GET /api/source} takes it, and must name a {@code .md} file under the {@code docs/}
     * directory of a project this portal has registered (decision 6). Empty for anything else.
     */
    @Override
    public java.util.Optional<String> readServedDocument(String path) throws IOException {
        if (path == null || path.isBlank()) return java.util.Optional.empty();
        Path file = worksDir.resolve(path).normalize();
        boolean served = file.getFileName() != null && file.getFileName().toString().endsWith(".md")
                && projects().stream().anyMatch(p -> file.startsWith(p.projectDir().resolve("docs").normalize()))
                && Files.isRegularFile(file);
        return served ? java.util.Optional.of(Files.readString(file, StandardCharsets.UTF_8)) : java.util.Optional.empty();
    }

    /**
     * Performs a full-text search across all project indexes and merges the results.
     *
     * @param q the search query string
     * @return list of result maps, each containing project, title, pagePath, and summary
     */

    private List<Map<String, String>> globalSearch(String q, String lang) {
        return globalSearch(q, lang, null);
    }

    /** As {@link #globalSearch(String, String)}, narrowed to the pages {@code scopeFilter} selects; every page when it is null. */
    private List<Map<String, String>> globalSearch(String q, String lang, org.apache.lucene.search.Query scopeFilter) {
        if (q.isBlank()) return List.of();

        List<String> projNames = new ArrayList<>();
        List<DirectoryReader> readers = new ArrayList<>();
        Map<String, String> searcherLocales = searcherLocales();
        for (var entry : searchers.entrySet()) {
            String key = entry.getKey();
            String keyLocale = searcherLocales.get(key);
            if (keyLocale == null || !keyLocale.equals(lang)) continue;
            ActorRef<LuceneSearcher> sRef = entry.getValue();
            if (!sRef.ask(LuceneSearcher::isAvailable).join()) continue;
            try {
                readers.add(sRef.ask(s -> { try { return s.getReader(); } catch (IOException e) { throw new RuntimeException(e); } }).join());
                projNames.add(key);
            } catch (Exception e) {
                System.err.println("Cannot open reader for " + key + ": " + e.getMessage());
            }
        }
        if (readers.isEmpty()) return List.of();

        int[] offsets = new int[readers.size()];
        for (int i = 1; i < readers.size(); i++) {
            offsets[i] = offsets[i - 1] + readers.get(i - 1).maxDoc();
        }

        try {
            var mr = new MultiReader(readers.toArray(new DirectoryReader[0]), false);
            var globalSearcher = new IndexSearcher(mr);
            org.apache.lucene.search.Query query = LuceneQueryBuilder.build(q, SearchIndexer.analyzerFor(lang),
                    org.apache.lucene.queryparser.classic.QueryParser.Operator.OR);
            if (scopeFilter != null) {
                query = new org.apache.lucene.search.BooleanQuery.Builder()
                        .add(query, org.apache.lucene.search.BooleanClause.Occur.MUST)
                        .add(scopeFilter, org.apache.lucene.search.BooleanClause.Occur.FILTER)
                        .build();
            }
            var topDocs = globalSearcher.search(query, 1000);
            var stored = globalSearcher.storedFields();

            List<Map<String, String>> results = new ArrayList<>();
            for (var sd : topDocs.scoreDocs) {
                int projIdx = projNames.size() - 1;
                for (int i = 0; i < offsets.length - 1; i++) {
                    if (sd.doc < offsets[i + 1]) { projIdx = i; break; }
                }
                var doc = stored.document(sd.doc);
                String body = doc.get("body") != null ? doc.get("body") : "";
                String desc = doc.get("description");
                String snippet = (desc != null && !desc.isBlank()) ? desc
                    : (body.length() > 250 ? body.substring(0, 250) + "…" : body);
                // Strip project name prefix from the searcher key to get the display project name
                String key = projNames.get(projIdx);
                String displayProject = key.contains(":") ? key.substring(0, key.indexOf(':')) : key;
                String pagePath = doc.get("path") != null ? doc.get("path") : "";
                results.add(Map.of(
                    "project",  displayProject,
                    "id",       doc.get("doc_id")   != null ? doc.get("doc_id")   : "",
                    "title",    doc.get("title")    != null ? doc.get("title")    : "",
                    "pagePath", pagePath,
                    // Served URL (project-prefixed), matching the HTML result href, so a fetch can read the page.
                    "path",     "/" + displayProject + pagePath,
                    "srcPath",  doc.get("src_path") != null ? doc.get("src_path") : "",
                    "summary",  snippet,
                    NAME_RANK,  String.valueOf(LuceneQueryBuilder.nameRank(sd.score))
                ));
            }
            return results;
        } catch (Exception e) {
            System.err.println("Global search error: " + e.getMessage());
            return List.of();
        }
    }

    /**
     * Full-text keyword search across ALL locales (Japanese + English + …). Each locale is searched
     * with its own analyzer via {@link #globalSearch(String, String)}, and the per-locale result
     * lists are interleaved (round-robin) so both languages surface near the top. There is no
     * language option in the UI: search always covers every locale present.
     *
     * @param q the query string
     * @return merged hit maps across every locale
     */
    private List<Map<String, String>> globalSearch(String q) {
        return globalSearch(q, (org.apache.lucene.search.Query) null);
    }

    /** As {@link #globalSearch(String)}, narrowed to the pages {@code scopeFilter} selects; every page when it is null. */
    private List<Map<String, String>> globalSearch(String q, org.apache.lucene.search.Query scopeFilter) {
        if (q.isBlank()) return List.of();
        java.util.LinkedHashSet<String> locales = new java.util.LinkedHashSet<>();
        for (String loc : searcherLocales().values()) if (loc != null) locales.add(loc);
        List<List<Map<String, String>>> perLocale = new ArrayList<>();
        int max = 0;
        for (String loc : locales) {
            List<Map<String, String>> r = globalSearch(q, loc, scopeFilter);
            if (!r.isEmpty()) { perLocale.add(r); max = Math.max(max, r.size()); }
        }
        List<Map<String, String>> merged = interleaveDedup(perLocale, max);
        // The page that has the name asked for comes first, whatever its language. The sort keeps the rest in order.
        merged.sort(java.util.Comparator.comparing((Map<String, String> m) -> m.get(NAME_RANK)).reversed());
        return merged;
    }

    /** The key of {@link LuceneQueryBuilder#nameRank} in a result of a search. */
    private static final String NAME_RANK = "nameRank";

    /** Round-robin interleave of per-locale result lists, deduplicated by the served "path". */
    private List<Map<String, String>> interleaveDedup(List<List<Map<String, String>>> lists, int max) {
        List<Map<String, String>> merged = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < max; i++) {
            for (List<Map<String, String>> r : lists) {
                if (i < r.size()) {
                    Map<String, String> m = r.get(i);
                    String key = m.getOrDefault("path", "");
                    if (key.isEmpty() || seen.add(key)) merged.add(m);
                }
            }
        }
        return merged;
    }

    /**
     * Reads the vector files from disk again and answers semantic questions from them hereafter.
     *
     * <p>Called after a build stage that rewrote them. The full-text side needs no such call: its
     * searcher reopens the Lucene index when the files under it change. The vectors are read in one
     * go into memory, so without this the portal answers from what it read at start-up, and a page
     * that has since moved keeps being offered at an address that is no longer there.
     */
    void reloadSemanticIndex() {
        List<Path> dirs = projects().stream().map(Project::projectDir).toList();
        SemanticIndex loaded = SemanticIndex.load(dirs, BuildStages.SEMANTIC_TOP_K);
        Map<String, List<Map<String, String>>> related = loaded == null ? Map.of()
                : loaded.servedMap((projectName, path) -> "/" + projectName + path);
        derived.tell(x -> x.installSemantic(loaded, related));
        System.out.println("Semantic related-docs: " + related.size() + " entries (reloaded)");
    }

    /** Queries a single project's Lucene index and appends matching results to the output list. */
    private void collectHits(String queryStr, Project proj, List<Map<String, String>> out) {
        ActorRef<LuceneSearcher> sRef = searchers.get(proj.name());
        if (sRef == null) return;
        try {
            var hits = sRef.ask(s -> { try { return s.search(queryStr, 1000); } catch (Exception e) { throw new RuntimeException(e); } }).join();
            for (var hit : hits) {
                out.add(Map.of(
                    "project",  proj.name(),
                    "title",    hit.title(),
                    "pagePath", hit.path(),
                    "summary",  hit.summary()
                ));
            }
        } catch (Exception e) {
            System.err.println("Search error [" + proj.name() + "]: " + e.getMessage());
        }
    }

    // ---- Per-project search endpoint ----------------------------

    /**
     * Handles per-project search requests ({@code GET /<project>/search?q=...}).
     * Returns results from a single project's index as a JSON array.
     */
    private void handleSearch(HttpExchange ex, Project proj) throws IOException {
        String q = HttpUtils.queryParam(ex, "q");
        String locale = HttpUtils.queryParam(ex, "locale");
        String key = (!locale.isEmpty()) ? proj.name() + ":" + locale : proj.name();
        ActorRef<LuceneSearcher> sRef = searchers.getOrDefault(key, searchers.get(proj.name()));
        HttpUtils.respond(ex, 200, "application/json; charset=UTF-8", searchWithSearcher(q, proj, sRef));
    }

    /**
     * Executes a Lucene search within a single project's index, returning up to 20 results
     * as a JSON array. Each result includes title, path (prefixed with project name), and summary.
     */
    private String searchWithProject(String queryStr, Project proj) {
        return searchWithSearcher(queryStr, proj, searchers.get(proj.name()));
    }

    private String searchWithSearcher(String queryStr, Project proj, ActorRef<LuceneSearcher> sRef) {
        if (sRef == null) return "[]";
        try {
            var hits = sRef.ask(s -> { try { return s.search(queryStr, 20); } catch (Exception e) { throw new RuntimeException(e); } }).join();
            var sb = new StringBuilder("[");
            boolean first = true;
            for (var hit : hits) {
                if (!first) sb.append(",");
                first = false;
                sb.append("{")
                  .append("\"title\":").append(jsonStr(hit.title())).append(",")
                  .append("\"path\":").append(jsonStr((proj.name().isEmpty() ? "" : "/" + proj.name()) + hit.path())).append(",")
                  .append("\"pagePath\":").append(jsonStr(hit.path())).append(",")
                  .append("\"project\":").append(jsonStr(proj.name())).append(",")
                  .append("\"summary\":").append(jsonStr(hit.summary()))
                  .append("}");
            }
            return sb.append("]").toString();
        } catch (Exception e) {
            System.err.println("Search error: " + e.getMessage());
            return "[]";
        }
    }

    // ---- Related documents API ----------------------------------

    /** GET /api/related?path=/project/some/page.html — returns up to 20 TF-IDF related docs as JSON. */
    private void handleRelated(HttpExchange ex) throws IOException {
        RelatedDocsView.writeJson(ex, relatedDocsFor(queryParam(ex, "path")));
    }

    /** GET /api/related-semantic?path=... — returns the precomputed embedding-based neighbours as JSON. */
    private void handleRelatedSemantic(HttpExchange ex) throws IOException {
        RelatedDocsView.writeJson(ex, semanticRelated().getOrDefault(queryParam(ex, "path"), List.of()));
    }

    /** GET /api/search-semantic?q=... — query-to-doc semantic search as JSON. */
    private void handleSearchSemantic(HttpExchange ex) throws IOException {
        String q = queryParam(ex, "q");
        try {
            RelatedDocsView.writeJsonText(ex, RelatedDocsView.hitsJson(
                    semanticSearch(q == null ? "" : q, scopeFilter(scopeIds(queryParam(ex, "scopes"))))));
        } catch (Exception e) {
            respond(ex, 500, "text/plain", "The search scopes cannot be used: " + e.getMessage());
        }
    }

    /** GET /search-semantic?q=... — semantic search results page (with a query box). */
    private void handleSearchSemanticPage(HttpExchange ex) throws IOException {
        String q = queryParam(ex, "q");
        String scopesParam = queryParam(ex, "scopes");
        List<Map<String, String>> hits;
        try {
            hits = semanticSearch(q, scopeFilter(scopeIds(scopesParam)));
        } catch (Exception e) {
            respond(ex, 500, "text/plain", "The search scopes cannot be used: " + e.getMessage());
            return;
        }
        respond(ex, 200, "text/html; charset=UTF-8", RelatedDocsView.searchResultsPage(base, q, hits, true, scopesParam, scopeLabel(scopesParam)));
    }

    /** Embeds the query and ranks all documents by cosine; empty if no index/query or the embed server is down. */
    private List<Map<String, String>> semanticSearch(String q) {
        try {
            return semanticSearch(q, null);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);  // not reached: only a filter reads an index
        }
    }

    /** The same search among the pages {@code filter} selects; {@code null} for every page. */
    private List<Map<String, String>> semanticSearch(String q, org.apache.lucene.search.Query filter) throws IOException {
        SemanticIndex semanticIndex = derived.ask(DerivedIndexes::semanticIndex).join();
        if (semanticIndex == null || q == null || q.isBlank()) {
            return List.of();
        }
        float[] qv = embed.embed(q);
        if (qv == null) {
            return List.of();
        }
        java.util.function.BiFunction<String, String, String> served = (projectName, path) -> "/" + projectName + path;
        if (filter == null) return semanticIndex.search(qv, SEARCH_TOP_N, served);
        return semanticIndex.search(qv, SEARCH_TOP_N, served, allowedPaths(filter)::contains);
    }

    /** GET /related?path=... — renders an HTML page with the TF-IDF related docs. */
    private void handleRelatedPage(HttpExchange ex) throws IOException {
        String docPath = queryParam(ex, "path");
        respond(ex, 200, "text/html; charset=UTF-8",
                RelatedDocsView.pageHtml(base, "Related", docPath, relatedDocsFor(docPath)));
    }

    /** GET /related-semantic?path=... — renders an HTML page with the embedding-based related docs. */
    private void handleRelatedSemanticPage(HttpExchange ex) throws IOException {
        String docPath = queryParam(ex, "path");
        respond(ex, 200, "text/html; charset=UTF-8",
                RelatedDocsView.pageHtml(base, "Related (semantic)", docPath,
                        semanticRelated().getOrDefault(docPath, List.of())));
    }

    /**
     * Extracts up to 20 related documents for the given portal-relative document path
     * (e.g. {@code /project/some/page.html}).  Used by both the JSON API and the HTML page.
     */
    /**
     * Resolves a served path against a project's output directory, or {@code null} when the result
     * sits outside it. {@code Path.resolve} hands back an absolute argument untouched and keeps
     * {@code ..} segments, so the leading slashes have to come off and the result has to be
     * normalised before it can be compared with the directory it is supposed to be inside.
     */
    private static Path underStaticDir(Project proj, String servedPath) {
        Path base = proj.staticDir();
        Path file = base.resolve(servedPath.replaceFirst("^/+", "")).normalize();
        return file.startsWith(base) ? file : null;
    }

    private List<Map<String, String>> relatedDocsFor(String docPath) {
        if (docPath == null || docPath.isBlank()) return List.of();

        String stripped = docPath.startsWith("/") ? docPath.substring(1) : docPath;
        int slash = stripped.indexOf('/');
        String projectName = slash >= 0 ? stripped.substring(0, slash) : stripped;
        String pagePath = slash >= 0 ? stripped.substring(slash) : "/";

        Project proj = project(projectName);
        if (proj == null) return List.of();

        // Determine locale from pagePath prefix
        String locale;
        if (pagePath.startsWith("/en/")) locale = "en";
        else if (pagePath.startsWith("/ja/")) locale = "ja";
        else locale = proj.defaultLocale();

        // Try all searchers for this project (any locale) to find the body text
        String bodyText = "";
        String altPath = pagePath.endsWith(".html")
            ? pagePath.substring(0, pagePath.length() - 5) + "/"
            : pagePath.replaceAll("/$", "") + ".html";
        for (var entry : searchers.entrySet()) {
            String key = entry.getKey();
            if (!key.equals(projectName) && !key.startsWith(projectName + ":")) continue;
            ActorRef<LuceneSearcher> candidate = entry.getValue();
            final String fp = pagePath, fa = altPath;
            String t = candidate.ask(s -> s.getBodyForPath(fp)).join();
            if (t.isBlank()) t = candidate.ask(s -> s.getBodyForPath(fa)).join();
            if (!t.isBlank()) { bodyText = t; break; }
        }
        // Fallback: read body text directly from static HTML file
        if (bodyText.isBlank()) {
            try {
                // pagePath is the caller's ?path= argument with the project name taken off, so it
                // goes through the same check handleStatic applies: resolve, normalise, and refuse
                // anything that landed outside the project's output directory.
                Path htmlFile = underStaticDir(proj, pagePath);
                if (htmlFile == null || !Files.exists(htmlFile)) {
                    htmlFile = underStaticDir(proj, altPath.replaceAll("/$", "/index.html"));
                }
                if (htmlFile != null && Files.exists(htmlFile)) {
                    String raw = Files.readString(htmlFile);
                    bodyText = raw.replaceAll("(?s)<script[^>]*>.*?</script>", " ")
                                  .replaceAll("(?s)<style[^>]*>.*?</style>", " ")
                                  .replaceAll("<[^>]+>", " ")
                                  .replaceAll("\\s+", " ")
                                  .trim();
                }
            } catch (Exception e) {
                System.err.println("Related docs HTML fallback failed: " + e.getMessage());
            }
        }

        if (bodyText.isBlank()) return List.of();

        try {
            return moreLikeThisAcrossProjects(bodyText, locale, pagePath);
        } catch (Exception e) {
            System.err.println("Related docs error: " + e.getMessage());
            return List.of();
        }
    }

    /** POST /api/find-related?lang=ja — body is plain text; returns top 20 related docs globally ranked by score. */
    private void handleFindRelated(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        String text = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        // The same writer /api/related and /api/search-semantic use, so all three routes answer
        // with one hit shape.
        RelatedDocsView.writeJsonText(ex, findRelatedJson(text));
    }

    /**
     * Translates one block of text, checking {@link #translationCache} first and only calling
     * {@link #translate} on a cache miss. The cache is shared across all projects since
     * translation does not depend on which project a paragraph came from. Returns {@code null}
     * on failure. Shared by {@link #handleTranslate} (REST) and the MCP {@code translate} tool.
     */
    private String translateCore(String text, String targetLang) {
        String key = TranslationCache.key(text, targetLang);
        String cached = translationCache.get(key);
        String result = cached != null ? cached : translate.translate(text, targetLang);
        if (result != null && cached == null) {
            translationCache.put(key, result);
        }
        return result;
    }

    /** The most blocks one page translation may carry, and the longest one block may be. */
    private static final int MAX_PAGE_BLOCKS = 3000;
    private static final int MAX_BLOCK_CHARS = 20_000;

    /**
     * How the page's blocks are translated: through quarkus-gpu-broker's job queue when
     * {@code GPU_BROKER_URL} is set, otherwise one at a time against the translation server. Decided
     * here, once, never switched while running (the rule {@link GpuBrokerOcrClient} follows too).
     */
    private PageTranslationJob.BlockTranslator blockTranslator() {
        if (GPU_BROKER != null) {
            return (text, lang) -> translate.translateViaBroker(GPU_BROKER, text, lang);
        }
        // askNow: the blocking call runs on a virtual thread of its own, and blocks run side by side.
        return (text, lang) -> Pending.of(translateCall.askNow(c -> c.translate(text, lang)));
    }

    /** Reads {@code {"blocks":[{"text":"...","lang":"..."}]}}, or {@code null} after answering 400. */
    private List<PageTranslationJob.Block> readBlocks(HttpExchange ex, Map<String, Object> body) throws IOException {
        if (!(body.get("blocks") instanceof List<?> raw) || raw.isEmpty() || raw.size() > MAX_PAGE_BLOCKS) {
            respond(ex, 400, "application/json", "{\"error\":\"blocks must hold 1 to " + MAX_PAGE_BLOCKS + " entries\"}");
            return null;
        }
        List<PageTranslationJob.Block> blocks = new ArrayList<>(raw.size());
        for (Object o : raw) {
            if (!(o instanceof Map<?, ?> m) || !(m.get("text") instanceof String text)
                    || !(m.get("lang") instanceof String lang)) {
                respond(ex, 400, "application/json", "{\"error\":\"each block needs text and lang\"}");
                return null;
            }
            // Stripped the way /api/translate strips, so one text is one cache entry on both routes.
            String stripped = text.strip();
            if (stripped.isEmpty() || stripped.length() > MAX_BLOCK_CHARS || lang.isBlank()) {
                respond(ex, 400, "application/json", "{\"error\":\"a block is empty or too long\"}");
                return null;
            }
            blocks.add(new PageTranslationJob.Block(stripped, lang));
        }
        return blocks;
    }

    /**
     * Handles {@code POST /api/translate-page}. Starts one Batch Job (kind {@code translate}) that
     * translates every block and fills {@link #translationCache}, and answers {@code {jobId, total}}
     * at once. The browser follows the job through {@link #handleImportStatus} and reads what is
     * finished through {@link #handleTranslateLookup}.
     */
    private void handleTranslatePage(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        Map<String, Object> body = McpJsonParser.parseObject(
            new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        List<PageTranslationJob.Block> blocks = readBlocks(ex, body);
        if (blocks == null) {
            return;
        }
        String label = body.get("label") instanceof String l && !l.isBlank() ? l : "page";
        PageTranslationJob work = new PageTranslationJob(blocks, translationCache, blockTranslator(), searcherSystem);
        var job = batchJobs.submit("translate", label, work::run, System.currentTimeMillis());
        respond(ex, 200, "application/json",
            "{\"jobId\":" + jsonStr(job.id()) + ",\"total\":" + blocks.size() + "}");
    }

    /**
     * Handles {@code POST /api/translate-lookup}. Answers {@code {"translations":[...]}}: for each
     * block in the request, its cached translation, or {@code null} when it has none yet.
     */
    private void handleTranslateLookup(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        Map<String, Object> body = McpJsonParser.parseObject(
            new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        List<PageTranslationJob.Block> blocks = readBlocks(ex, body);
        if (blocks == null) {
            return;
        }
        StringBuilder sb = new StringBuilder("{\"translations\":[");
        for (int i = 0; i < blocks.size(); i++) {
            if (i > 0) sb.append(',');
            PageTranslationJob.Block b = blocks.get(i);
            String cached = translationCache.get(TranslationCache.key(b.text(), b.lang()));
            sb.append(cached == null ? "null" : jsonStr(cached));
        }
        respond(ex, 200, "application/json; charset=UTF-8", sb.append("]}").toString());
    }

    /** The most candidate pairs one page may ask about. */
    private static final int MAX_JOIN_PAIRS = 3000;

    /**
     * How a paragraph-join question reaches the local LLM: through quarkus-gpu-broker's queue when
     * {@code GPU_BROKER_URL} is set, otherwise to the translation server, as {@link #blockTranslator} does.
     */
    private ParagraphJoinJudge.Asker joinAsker() {
        if (GPU_BROKER != null) {
            return (system, user) -> translate.chatViaBroker(GPU_BROKER, system, user);
        }
        // askNow: the blocking call runs on a virtual thread of its own, and questions run side by side.
        return (system, user) -> Pending.of(
                chatCall.askNow(c -> c.chat(system, user, (int) ParagraphJoinJudge.ANSWER_TIMEOUT_SECONDS)));
    }

    /**
     * Handles {@code POST /api/join-check}. Body {@code {"pairs":[{"a":"...","b":"..."}]}}: candidate pairs
     * of adjacent paragraphs the browser found. Answers {@code {"join":[true,false,...]}}, one per pair:
     * whether B continues the sentence A leaves unfinished, as {@link ParagraphJoinJudge} decides it.
     */
    private void handleJoinCheck(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        Map<String, Object> body = McpJsonParser.parseObject(
            new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        if (!(body.get("pairs") instanceof List<?> raw) || raw.size() > MAX_JOIN_PAIRS) {
            respond(ex, 400, "application/json", "{\"error\":\"pairs must hold at most " + MAX_JOIN_PAIRS + " entries\"}");
            return;
        }
        List<ParagraphJoinJudge.Pair> pairs = new ArrayList<>(raw.size());
        for (Object o : raw) {
            if (!(o instanceof Map<?, ?> m) || !(m.get("a") instanceof String a) || !(m.get("b") instanceof String b)) {
                respond(ex, 400, "application/json", "{\"error\":\"each pair needs a and b\"}");
                return;
            }
            pairs.add(new ParagraphJoinJudge.Pair(a, b));
        }
        List<Boolean> join = joinJudge.judge(pairs);
        StringBuilder sb = new StringBuilder("{\"join\":[");
        for (int i = 0; i < join.size(); i++) sb.append(i > 0 ? "," : "").append(join.get(i));
        respond(ex, 200, "application/json", sb.append("]}").toString());
    }

    /**
     * Handles {@code POST /api/translate?lang=English}. The request body is the raw source
     * text of one block (paragraph, heading, list item, or table row).
     */
    private void handleTranslate(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        String targetLang = queryParam(ex, "lang");
        String text = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).strip();
        if (text.isEmpty() || targetLang.isEmpty()) {
            respond(ex, 400, "text/plain", "Missing text or lang");
            return;
        }
        String result = translateCore(text, targetLang);
        if (result == null) {
            respond(ex, 502, "application/json", "{\"error\":\"translation failed\"}");
            return;
        }
        respond(ex, 200, "application/json; charset=UTF-8",
            "{\"translation\":" + jsonStr(result) + "}");
    }

    /**
     * Handles {@code POST /api/import/pdf/start}. Form fields: {@code path} (absolute path of the
     * PDF on this server's filesystem — the browser never uploads the file's bytes, matching
     * {@code quarkus-english-drill}'s Import screen), {@code project}, {@code destPath} (directory
     * under that project's {@code docs/} to write into), {@code backend} ({@code yomitoku},
     * {@code marker} or {@code yomitoku-marker}), {@code pagesPerFile}, {@code title} (optional,
     * defaults to the filename).
     * Registers a {@link PdfImportJobActor} as a named child of {@link #searcherSystem} and starts
     * it immediately ({@code ref.tell(PdfImportJobActor::start)}) — the job runs to completion on
     * its own actor thread, independent of this request or the browser connection. Returns
     * {@code {jobId, totalPages}} right away; the browser polls {@link #handleImportStatus}.
     */
    private void handleImportPdfStart(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        Map<String, String> form = parseFormBody(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String srcPathStr = form.get("path");
        if (srcPathStr == null || srcPathStr.isBlank()) {
            respond(ex, 400, "application/json", "{\"error\":\"missing path\"}");
            return;
        }
        Path srcPath = Path.of(srcPathStr).normalize();
        if (!Files.exists(srcPath)) {
            respond(ex, 404, "application/json", "{\"error\":\"file not found: " + srcPathStr.replace("\"", "'") + "\"}");
            return;
        }
        OcrClient ocr = ocrClients.get(form.get("backend"));
        if (ocr == null) {
            respond(ex, 400, "application/json", "{\"error\":\"unknown backend\"}");
            return;
        }
        ImportTarget target = resolveImportTarget(ex, form);
        if (target == null) {
            return;
        }
        int pagesPerFile;
        try {
            pagesPerFile = Integer.parseInt(form.get("pagesPerFile"));
        } catch (NumberFormatException e) {
            pagesPerFile = 10;
        }
        if (pagesPerFile < 1) pagesPerFile = 10;

        int totalPages;
        String jobId;
        try {
            boolean splitChapters = "true".equals(form.get("splitChapters"));
            var started = submitPdfImport(srcPath, ocr, target, pagesPerFile, form.get("title"), splitChapters);
            jobId = started.getKey();
            totalPages = started.getValue();
        } catch (Exception e) {
            respond(ex, 400, "application/json", "{\"error\":\"could not read PDF\"}");
            return;
        }

        respond(ex, 200, "application/json",
            "{\"jobId\":" + jsonStr(jobId) + ",\"totalPages\":" + totalPages + "}");
    }

    /**
     * Registers one PDF import job and starts it.
     *
     * @param title the document title, or {@code null}/blank for the filename without extension
     * @param splitChapters whether the local LLM judges the chapter boundaries and the files are
     *                      written under {@code Chap01}, {@code Chap02}, ... (see {@link PdfImportJob})
     * @return the new job's id and the PDF's page count
     * @throws Exception if the file cannot be read as a PDF; nothing has been submitted then
     */
    private Map.Entry<String, Integer> submitPdfImport(Path srcPath, OcrClient ocr, ImportTarget target,
                                                       int pagesPerFile, String title,
                                                       boolean splitChapters) throws Exception {
        byte[] pdfBytes = Files.readAllBytes(srcPath);
        int totalPages = PdfPageSplitter.pageCount(pdfBytes);
        String stem = PageRenderer.stripExtension(srcPath.getFileName().toString());
        PdfImportJob work = new PdfImportJob(pdfBytes, target.destDir(), stem, ocr, pagesPerFile,
            totalPages, (title == null || title.isBlank()) ? stem : title,
            target.fileDisplayPrefix(), rebuildAfterImport(target.project()),
            splitChapters ? new ChapterBoundaryClient(translate) : null);
        var job = batchJobs.submit("pdf", srcPath.getFileName().toString(),
            work::run, System.currentTimeMillis());
        return Map.entry(job.id(), totalPages);
    }

    /**
     * Handles {@code POST /api/import/pdf/bulk}. Form fields as {@link #handleImportPdfStart}, except
     * {@code path} names a directory and there is no {@code title}. Starts one PDF import job for each
     * {@code .pdf} file directly inside it (not recursive), in filename order, each submitted
     * exactly as {@link #handleImportPdfStart} would. A file that cannot be read as a PDF is
     * skipped and named in the reply. Returns {@code {started, skipped:[filename...]}}.
     *
     * <p>With {@code splitChapters=true} each PDF is split into chapters as in
     * {@link #handleImportPdfStart}, and is written under a directory named after the PDF (see
     * {@link ChapterSplitter#bookDirectoryName}) so that one book's {@code Chap01} cannot overwrite
     * another's.</p>
     */
    private void handleImportPdfBulk(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        Map<String, String> form = parseFormBody(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String dirStr = form.get("path");
        if (dirStr == null || dirStr.isBlank()) {
            respond(ex, 400, "application/json", "{\"error\":\"missing path\"}");
            return;
        }
        Path dir = Path.of(dirStr).normalize();
        if (!Files.isDirectory(dir)) {
            respond(ex, 404, "application/json", "{\"error\":\"directory not found: " + dirStr.replace("\"", "'") + "\"}");
            return;
        }
        OcrClient ocr = ocrClients.get(form.get("backend"));
        if (ocr == null) {
            respond(ex, 400, "application/json", "{\"error\":\"unknown backend\"}");
            return;
        }
        ImportTarget target = resolveImportTarget(ex, form);
        if (target == null) {
            return;
        }
        int pagesPerFile;
        try {
            pagesPerFile = Integer.parseInt(form.get("pagesPerFile"));
        } catch (NumberFormatException e) {
            pagesPerFile = 10;
        }
        if (pagesPerFile < 1) pagesPerFile = 10;

        List<Path> pdfs;
        try (var entries = Files.list(dir)) {
            pdfs = entries
                .filter(f -> Files.isRegularFile(f) && f.getFileName().toString().toLowerCase().endsWith(".pdf"))
                .sorted()
                .toList();
        }
        if (pdfs.isEmpty()) {
            respond(ex, 400, "application/json", "{\"error\":\"no PDF files in the directory\"}");
            return;
        }
        // Each PDF is submitted exactly as a single PDF import would be. With the chapter split
        // each one is a book of its own, so it gets a directory of its own: otherwise every book's
        // Chap01, Chap02 ... would land in the same place.
        boolean splitChapters = "true".equals(form.get("splitChapters"));
        int started = 0;
        List<String> skipped = new ArrayList<>();
        for (Path pdf : pdfs) {
            try {
                ImportTarget bookTarget = target;
                if (splitChapters) {
                    String book = ChapterSplitter.bookDirectoryName(pdf.getFileName().toString());
                    bookTarget = new ImportTarget(target.project(), target.destDir().resolve(book),
                            target.fileDisplayPrefix() + "/" + book);
                }
                submitPdfImport(pdf, ocr, bookTarget, pagesPerFile, null, splitChapters);
                started++;
            } catch (Exception e) {
                skipped.add(pdf.getFileName().toString());
            }
        }
        StringBuilder json = new StringBuilder("{\"started\":").append(started).append(",\"skipped\":[");
        for (int i = 0; i < skipped.size(); i++) {
            if (i > 0) json.append(',');
            json.append(jsonStr(skipped.get(i)));
        }
        respond(ex, 200, "application/json", json.append("]}").toString());
    }

    /**
     * Handles {@code GET /api/import/status?jobId=...} for an import of any kind. Reads the job's
     * progress through the registry, whose writes happen on the job's own actor thread, so it never
     * observes a half-updated state.
     */
    private void handleImportStatus(HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        String jobId = queryParam(ex, "jobId");
        com.scivicslab.jobregistry.Job<?> job = batchJobs.get(jobId);
        if (job == null) {
            respond(ex, 404, "application/json", "{\"error\":\"unknown or expired jobId\"}");
            return;
        }
        respond(ex, 200, "application/json", importJobJson(job));
    }


    /**
     * Handles {@code GET /api/import/jobs}. Every import this process is holding, of every kind,
     * newest first, so the Import screen can show them all instead of one at a time — the point of
     * starting a job being to walk away and start the next one.
     */
    private void handleImportJobs(HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (com.scivicslab.jobregistry.Job<?> job : batchJobs.recent()) {
            if (!first) sb.append(",");
            first = false;
            sb.append(importJobJson(job));
        }
        sb.append("]");
        respond(ex, 200, "application/json", sb.toString());
    }

    /**
     * Handles {@code POST /api/import/clear}. JSON body {@code {"jobId":"..."}}. Forgets a
     * finished job so it leaves the list; a running job is refused.
     */
    private void handleImportClear(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        Map<String, Object> body = McpJsonParser.parseObject(
            new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String jobId = body.get("jobId") instanceof String s ? s : null;
        com.scivicslab.jobregistry.Job<?> cleared = jobId == null ? null : batchJobs.get(jobId);
        if (jobId == null || !batchJobs.remove(jobId)) {
            respond(ex, 409, "application/json", "{\"error\":\"still running, or no such job\"}");
            return;
        }
        // An export's PDF goes with its job (ExportToPdf_261119_oo01).
        if (cleared != null && cleared.result() instanceof ExportOutcome out) {
            PdfExportJob.deleteDirectory(out.workDirectory());
        }
        exportWorkDirectories.tell(ledger -> ledger.forget(jobId));
        respond(ex, 200, "application/json", "{\"status\":\"ok\"}");
    }

    /**
     * Handles {@code GET /api/export/dirs?project=...}: the directories under the project's {@code docs/} whose export
     * holds at least two documents, as paths relative to {@code docs/}, the whole project ({@code ""}) first
     * (ExportToPdf_261119_oo01).
     */
    private void handleExportDirs(HttpExchange ex) throws IOException {
        Project proj = project(queryParam(ex, "project"));
        if (proj == null) {
            respond(ex, 404, "application/json", "{\"error\":\"Project not found\"}");
            return;
        }
        Path docs = proj.projectDir().resolve("docs");
        SiteNode sidebarTree = new NavTreeBuilder(docs, new MarkdownConverter(), null, null, null).build();
        List<String> dirs = PdfExportDirectories.listDirectoriesToOffer(docs, sidebarTree);
        StringBuilder sb = new StringBuilder("{\"dirs\":[");
        for (int i = 0; i < dirs.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append(jsonStr(dirs.get(i)));
        }
        respond(ex, 200, "application/json", sb.append("]}").toString());
    }

    /**
     * Handles {@code POST /api/export/pdf/start}. JSON body {@code {"project": "...", "dir": "...", "orientation": "auto|portrait|landscape"}}, {@code dir}
     * relative to the project's {@code docs/} ({@code ""} for the whole project). Starts an export job and answers its
     * id at once (ExportToPdf_261119_oo01).
     */
    private void handleExportStart(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        Map<String, Object> body = McpJsonParser.parseObject(
            new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        Project proj = body.get("project") instanceof String s ? project(s) : null;
        if (proj == null) {
            refuseExport(ex, 404, "Project not found: " + body.get("project"));
            return;
        }
        String dir = body.get("dir") instanceof String s ? s.replace('\\', '/').replaceAll("^/+|/+$", "") : "";
        Path docs = proj.projectDir().resolve("docs").normalize();
        Path chosen = docs.resolve(dir).normalize();
        if (!chosen.startsWith(docs) || !Files.isDirectory(chosen)) {
            refuseExport(ex, 400, "no such directory under docs/: " + dir + " (project " + proj.name() + ")");
            return;
        }
        java.util.Optional<PrintOrientation> orientation = PrintOrientation.parse(body.get("orientation"));
        if (orientation.isEmpty()) {
            refuseExport(ex, 400, "orientation must be auto, portrait or landscape: " + body.get("orientation"));
            return;
        }
        java.util.Optional<Path> chrome = ChromePrinter.findChrome();
        if (chrome.isEmpty()) {
            refuseExport(ex, 500, "no Chrome to print with: set -D" + ChromePrinter.PROPERTY
                + " or put one of " + ChromePrinter.CANDIDATES + " on PATH");
            return;
        }
        // The directory as the file system names it, so that the label and the PDF's name follow what was found.
        String directory = docs.relativize(chosen).toString().replace('\\', '/');
        Path workDir = Files.createTempDirectory(PdfExportJob.WORK_DIRECTORY_PREFIX);
        PdfExportJob work = new PdfExportJob(proj.name(), docs, proj.staticDir(), directory, workDir,
            new ChromePrinter(chrome.get()), exportBuilds.ask(b -> b.forProject(proj)).join(),
            new ProjectBuildGate.Turn(buildGate, proj.name()), orientation.get());
        String label = proj.name() + (directory.isEmpty() ? "" : "/" + directory);
        com.scivicslab.jobregistry.Job<?> job = batchJobs.submit("export", label, work::exportToPdf, System.currentTimeMillis());
        String startedJobId = job.id();
        exportWorkDirectories.tell(ledger -> ledger.remember(startedJobId, workDir));
        exportWorkDirectories.tell(ledger -> ledger.sweep(this::registryStillKnows));
        EXPORT_LOGGER.log(java.util.logging.Level.INFO, "Export started: project {0}, directory ''{1}'', job {2}",
            new Object[] {proj.name(), directory, job.id()});
        respond(ex, 202, "application/json", "{\"jobId\":" + jsonStr(job.id()) + "}");
    }

    /** Whether the registry still lists the job; a map read, so the ledger actor may call it without waiting on an actor. */
    private boolean registryStillKnows(String jobId) {
        return batchJobs.get(jobId) != null;
    }

    /** Answers a request to start an export with an error, and logs it: a press of Make PDF must leave a trace. */
    private void refuseExport(HttpExchange ex, int status, String message) throws IOException {
        EXPORT_LOGGER.log(java.util.logging.Level.WARNING, "Export not started: {0}", message);
        respond(ex, status, "application/json", "{\"error\":" + jsonStr(message) + "}");
    }

    /** Handles {@code GET /api/export/download?jobId=...}: the PDF of a finished export, as a download. */
    private void handleExportDownload(HttpExchange ex) throws IOException {
        com.scivicslab.jobregistry.Job<?> job = batchJobs.get(queryParam(ex, "jobId"));
        if (job == null || !(job.result() instanceof ExportOutcome out) || out.pdf() == null
                || !Files.isRegularFile(out.pdf())) {
            respond(ex, 404, "application/json", "{\"error\":\"no finished export with that jobId\"}");
            return;
        }
        String name = out.pdf().getFileName().toString();
        ex.getResponseHeaders().set("Content-Type", "application/pdf");
        ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + name.replaceAll("[^A-Za-z0-9._-]", "_")
            + "\"; filename*=UTF-8''" + java.net.URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20"));
        ex.sendResponseHeaders(200, Files.size(out.pdf()));
        try (java.io.OutputStream os = ex.getResponseBody()) {
            Files.copy(out.pdf(), os);
        }
    }

    /** One import as the Import screen reads it. Shared by the list and the single-job status.
     *  {@code kind} is what lets the browser word a video job's line differently from a PDF's,
     *  whose {@code currentPage}/{@code totalPages} are a real page count rather than one step. */
    private String importJobJson(com.scivicslab.jobregistry.Job<?> job) {
        ImportOutcome r = job.result() instanceof ImportOutcome got ? got : ImportOutcome.NOTHING_YET;
        // The browser's vocabulary predates the registry's: a cancelled job reads as "stopped", and
        // only a genuine failure carries an error string.
        String state = switch (job.state()) {
            case RUNNING -> "running";
            case DONE -> "done";
            case ERROR -> "error";
            case CANCELLED -> "stopped";
        };
        return "{\"jobId\":" + jsonStr(job.id())
            + ",\"kind\":" + jsonStr(job.kind())
            + ",\"label\":" + jsonStr(job.label())
            + ",\"phase\":" + jsonStr(job.phase() == null ? "" : job.phase())
            + ",\"currentPage\":" + job.done() + ",\"totalPages\":" + job.total()
            + ",\"lastFile\":" + jsonStr(r.lastFile()) + ",\"totalImages\":" + r.totalImages()
            + ",\"state\":" + jsonStr(state)
            + ",\"message\":" + jsonStr(job.result() instanceof BuildOutcome b ? b.message() : "")
            + (job.result() instanceof ExportOutcome e
                ? ",\"exportPages\":" + e.pages() + ",\"exportDocuments\":" + e.documents()
                  + ",\"exportWarning\":" + jsonStr(e.warning())
                  + ",\"exportFile\":" + jsonStr(e.pdf() == null ? "" : e.pdf().getFileName().toString())
                : "")
            + ",\"error\":" + (job.state() == com.scivicslab.jobregistry.Job.State.ERROR
                                 ? jsonStr(job.error()) : "null") + "}";
    }

    /**
     * Handles {@code POST /api/import/stop}. JSON body {@code {"jobId":"..."}}. Requests the job
     * stop before its next step starts — whatever it has already written is kept.
     */
    private void handleImportStop(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        Map<String, Object> body = McpJsonParser.parseObject(
            new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String jobId = body.get("jobId") instanceof String s ? s : null;
        if (jobId == null || batchJobs.get(jobId) == null) {
            respond(ex, 404, "application/json", "{\"error\":\"unknown or expired jobId\"}");
            return;
        }
        com.scivicslab.jobregistry.Job<?> toStop = batchJobs.get(jobId);
        if ("export".equals(toStop.kind()) && !PdfExportJob.mayBeStopped(toStop)) {
            respond(ex, 409, "application/json", "{\"error\":\"the export is rebuilding the HTML, which cannot be stopped half way; Stop works once it prints\"}");
            return;
        }
        batchJobs.stop(jobId);
        respond(ex, 200, "application/json", "{\"status\":\"ok\"}");
    }

    /**
     * Handles {@code POST /api/import/word}. Form fields: {@code path} (absolute path of the
     * {@code .docx} on this server's filesystem), {@code project}, {@code destPath} (directory
     * under that project's {@code docs/} to write into), {@code title} (optional, defaults to the
     * filename). No OCR — Word documents carry their own text layer. Writes {@code <stem>/<stem>.md}
     * and, when the document has embedded images, {@code <stem>/img1.png} etc. directly alongside it
     * (no {@code images/} subdirectory — matching every hand-authored image in this project's own
     * docs) — one directory per document, per {@code HtmlSaurus_260806_oo01}'s file/directory naming
     * convention, so a second import into the same {@code destPath} cannot collide with this one's
     * image filenames (see {@link WordImportService}).
     */
    private void handleImportWord(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        Map<String, String> form = parseFormBody(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String srcPathStr = form.get("path");
        if (srcPathStr == null || srcPathStr.isBlank()) {
            respond(ex, 400, "application/json", "{\"error\":\"missing path\"}");
            return;
        }
        Path srcPath = Path.of(srcPathStr).normalize();
        if (!Files.exists(srcPath)) {
            respond(ex, 404, "application/json", "{\"error\":\"file not found: " + srcPathStr.replace("\"", "'") + "\"}");
            return;
        }
        ImportTarget target = resolveImportTarget(ex, form);
        if (target == null) {
            return;
        }
        Project proj = target.project();
        Path destDir = target.destDir();

        String filename = srcPath.getFileName().toString();
        String stem = PageRenderer.stripExtension(filename);
        String title = form.get("title");
        WordImportService.Result result;
        try {
            result = WordImportService.convert(Files.readAllBytes(srcPath), filename,
                (title == null || title.isBlank()) ? stem : title);
        } catch (Exception e) {
            System.err.println("Word import failed for " + filename + ": " + e.getMessage());
            respond(ex, 400, "application/json", "{\"error\":\"could not read .docx\"}");
            return;
        }

        // One document = one directory (HtmlSaurus_260806_oo01): the .md file and its images sit
        // together, flat, under a directory named after the document, so a second import into the
        // same destPath cannot collide with this one's image filenames.
        Path docDir = destDir.resolve(stem);
        Files.createDirectories(docDir);
        Path mdPath = docDir.resolve(stem + ".md");
        Files.writeString(mdPath, result.markdown(), StandardCharsets.UTF_8);
        for (var e : result.images().entrySet()) {
            Files.write(docDir.resolve(e.getKey()), e.getValue());
        }
        rebuildAfterImport(proj).run();
        respond(ex, 200, "application/json",
            "{\"status\":\"ok\",\"file\":" + jsonStr(target.fileDisplayPrefix() + "/" + stem + "/" + stem + ".md")
            + ",\"images\":" + result.images().size() + "}");
    }

    /**
     * Handles {@code POST /api/import/text}. Form fields: {@code path} (absolute path of the text
     * file on this server's filesystem), {@code project}, {@code destPath}, {@code title}
     * (optional, defaults to the title of an HTML file, else to the filename) and
     * {@code pagesPerFile} (optional, defaults to 10; a longer text becomes several documents, see
     * {@link TextMarkdown#split}). Writes {@code <stem>/<stem>.md}, the same one-document = one-directory shape
     * {@link #handleImportWord} writes (see {@link TextImportService}).
     */
    private void handleImportText(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        Map<String, String> form = parseFormBody(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String srcPathStr = form.get("path");
        if (srcPathStr == null || srcPathStr.isBlank()) {
            respond(ex, 400, "application/json", "{\"error\":\"missing path\"}");
            return;
        }
        Path srcPath = Path.of(srcPathStr.strip()).normalize();
        if (!Files.isRegularFile(srcPath)) {
            respond(ex, 404, "application/json", "{\"error\":\"file not found: " + jsonSafe(srcPathStr) + "\"}");
            return;
        }
        ImportTarget target = resolveImportTarget(ex, form);
        if (target == null) {
            return;
        }

        String filename = srcPath.getFileName().toString();
        TextImportService.Result result;
        try {
            result = TextImportService.convert(Files.readAllBytes(srcPath), filename, form.get("title"));
        } catch (IOException e) {
            System.err.println("Text import failed for " + filename + ": " + e.getMessage());
            respond(ex, 400, "application/json",
                "{\"error\":\"could not read that file: " + jsonSafe(e.getMessage()) + "\"}");
            return;
        }

        String stem = PageRenderer.stripExtension(filename);
        Map<String, String> files = TextImportService.files(
                stem, result.title(), result.markdown(), result.text(), pagesPerFile(form));
        String first = writeDocuments(target, files);
        rebuildAfterImport(target.project()).run();
        respond(ex, 200, "application/json",
            "{\"status\":\"ok\",\"file\":" + jsonStr(first) + ",\"files\":" + files.size() + "}");
    }

    /** The {@code pagesPerFile} field of an import form; 10 when it is missing or not a positive number. */
    private static int pagesPerFile(Map<String, String> form) {
        try {
            int n = Integer.parseInt(form.get("pagesPerFile"));
            return n < 1 ? 10 : n;
        } catch (NumberFormatException e) {
            return 10;
        }
    }

    /**
     * Writes each document as {@code <name>/<name>.md} under the import's destination.
     *
     * @return the first one's path, as shown in the browser
     */
    private static String writeDocuments(ImportTarget target, Map<String, String> files) throws IOException {
        String first = null;
        for (var file : files.entrySet()) {
            String name = file.getKey();
            Path docDir = target.destDir().resolve(name);
            Files.createDirectories(docDir);
            Files.writeString(docDir.resolve(name + ".md"), file.getValue(), StandardCharsets.UTF_8);
            if (first == null) first = target.fileDisplayPrefix() + "/" + name + "/" + name + ".md";
        }
        return first;
    }

    /**
     * Where one import writes: the project it names, the directory under that project's
     * {@code docs/} it resolves to, and how finished files there are named back to the browser.
     */
    private record ImportTarget(Project project, Path destDir, String fileDisplayPrefix) {}

    /**
     * Reads the {@code project} and {@code destPath} fields every import form carries, refusing a
     * project this portal does not serve and a {@code destPath} that climbs out of the project's
     * {@code docs/}.
     *
     * @return where to write, or {@code null} after this method has already answered {@code ex}
     *         with the reason it will not
     */
    private ImportTarget resolveImportTarget(HttpExchange ex, Map<String, String> form) throws IOException {
        Project proj = project(form.get("project"));
        if (proj == null) {
            respond(ex, 404, "application/json", "{\"error\":\"unknown project\"}");
            return null;
        }
        String destPath = Objects.requireNonNullElse(form.get("destPath"), "");
        Path docsDir = proj.projectDir().resolve("docs");
        Path destDir = docsDir.resolve(destPath).normalize();
        if (!destDir.startsWith(docsDir)) {
            respond(ex, 400, "application/json", "{\"error\":\"path traversal not allowed\"}");
            return null;
        }
        return new ImportTarget(proj, destDir, proj.name() + "/docs/" + destPath);
    }

    /** Rebuilds one project's HTML and search index, so a just-imported document is readable and
     *  findable without anyone pressing Update. A failed rebuild is reported, not thrown: the
     *  document is already on disk, and the next build picks it up. */
    private Runnable rebuildAfterImport(Project proj) {
        return () -> {
            try {
                runBuildStage(proj, "html", null);
                runBuildStage(proj, "index", null);
            } catch (Exception e) {
                System.err.println("Post-import rebuild failed for " + proj.name() + ": " + e.getMessage());
            }
        };
    }

    /**
     * Handles {@code POST /api/import/web}. Form fields: {@code url}, {@code project},
     * {@code destPath}, {@code title} (optional, defaults to the page's own title) and
     * {@code filename} (optional, defaults to a stem derived from that title). Writes
     * {@code <stem>/<stem>.md} plus the article's images alongside it, the same one-document =
     * one-directory shape {@link #handleImportWord} writes.
     *
     * <p>Synchronous, unlike the PDF and video imports: fetching a page and its images takes
     * seconds, not the minutes that make a background job worth its complexity.
     */
    private void handleImportWeb(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        Map<String, String> form = parseFormBody(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String url = form.get("url");
        if (url == null || url.isBlank()) {
            respond(ex, 400, "application/json", "{\"error\":\"missing url\"}");
            return;
        }
        ImportTarget target = resolveImportTarget(ex, form);
        if (target == null) {
            return;
        }

        WebImportService.Result result;
        try {
            result = WebImportService.fetch(url.trim(), form.get("title"));
        } catch (Exception e) {
            System.err.println("Web import failed for " + url + ": " + e.getMessage());
            respond(ex, 400, "application/json",
                "{\"error\":\"could not read that page: " + jsonSafe(e.getMessage()) + "\"}");
            return;
        }

        String filename = form.get("filename");
        String stem = filename == null || filename.isBlank()
                ? WebImportService.titleToStem(result.title()) : filename.strip();
        Map<String, String> files = result.text() == null ? Map.of(stem, result.markdown())
                : TextImportService.files(stem, result.title(), result.markdown(), result.text(), pagesPerFile(form));
        String first = writeDocuments(target, files);
        for (var image : result.images().entrySet()) {   // only a page that stays one file has any
            Files.write(target.destDir().resolve(stem).resolve(image.getKey()), image.getValue());
        }

        rebuildAfterImport(target.project()).run();
        respond(ex, 200, "application/json",
            "{\"status\":\"ok\",\"file\":" + jsonStr(first) + ",\"files\":" + files.size()
            + ",\"images\":" + result.images().size() + "}");
    }

    /**
     * Handles {@code POST /api/import/video/start}. Form fields: {@code url}, {@code project},
     * {@code destPath}, {@code title} (optional) and {@code filename} (optional, defaults to a stem
     * derived from the video's title). Returns a job id at once; the transcript takes minutes, so
     * the work runs on its own actor and the browser watches it in the Batch Job list.
     */
    private void handleImportVideoStart(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        Map<String, String> form = parseFormBody(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String url = form.get("url");
        if (url == null || url.isBlank()) {
            respond(ex, 400, "application/json", "{\"error\":\"missing url\"}");
            return;
        }
        ImportTarget target = resolveImportTarget(ex, form);
        if (target == null) {
            return;
        }
        VideoImportJob work = new VideoImportJob(url.trim(), transcripts, target.destDir(),
            form.get("filename"), form.get("title"), target.fileDisplayPrefix(),
            rebuildAfterImport(target.project()));
        var job = batchJobs.submit("video", url.trim(), work::run, System.currentTimeMillis());
        respond(ex, 200, "application/json", "{\"jobId\":" + jsonStr(job.id()) + "}");
    }

    /** A message safe to place inside a JSON string literal this class builds by hand. */
    private static String jsonSafe(String message) {
        return message == null ? "unknown" : message.replace("\\", "/").replace("\"", "'");
    }

    /** POST /find-related — form submission; renders an HTML page with up to 20 similar docs. */
    private void handleFindRelatedPage(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        String rawBody = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, String> params = parseFormBody(rawBody);
        String text = params.getOrDefault("text", "").strip();
        String scopesParam = params.getOrDefault("scopes", "");

        List<Map<String, String>> hits;
        try {
            hits = moreLikeThisAllLocales(text, "", scopeFilter(scopeIds(scopesParam)));
        } catch (Exception e) {
            System.err.println("find-related page error: " + e.getMessage());
            hits = List.of();
        }

        String snippet = text.length() > 120 ? text.substring(0, 120) + "…" : text;
        var sb = new StringBuilder();
        sb.append("""
            <!DOCTYPE html>
            <html lang="ja">
            <head>
              <meta charset="UTF-8">
              <meta name="viewport" content="width=device-width, initial-scale=1.0">
              <title>Find Related Documents</title>
              <style>
                * { box-sizing: border-box; margin: 0; padding: 0; }
                body { font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif;
                       background: #f6f7f8; min-height: 100vh; }
                header { background: #1c1e21; color: #fff; padding: 1rem 2rem;
                         display: flex; align-items: center; gap: 1.5rem; }
                header a.home { color: #fff; text-decoration: none; font-weight: 700; font-size: 1.1rem; }
                header a.home:hover { color: #aaa; }
                main { max-width: 860px; margin: 2rem auto; padding: 0 1.5rem; }
                .query-box { background: #fff; border: 1px solid #e3e4e5; border-radius: 8px;
                             padding: 1rem 1.25rem; margin-bottom: 1.5rem;
                             font-size: 0.875rem; color: #555; }
                .query-label { font-weight: 700; color: #1c1e21; margin-bottom: 0.4rem; }
                .query-text { color: #555; white-space: pre-wrap; word-break: break-word; }
                .result-count { color: #666; font-size: 0.875rem; margin-bottom: 1.5rem; }
                .result-count strong { color: #1c1e21; }
                .result { background: #fff; border: 1px solid #e3e4e5; border-radius: 8px;
                          padding: 1rem 1.25rem; margin-bottom: 0.75rem;
                          text-decoration: none; display: block; color: inherit;
                          transition: box-shadow 0.15s, border-color 0.15s; }
                .result:hover { box-shadow: 0 3px 10px rgba(0,0,0,0.08); border-color: #3578e5; }
                .result-project { font-size: 0.72rem; font-weight: 700; color: #3578e5;
                                  text-transform: uppercase; letter-spacing: 0.05em; }
                .result-title { font-size: 1rem; font-weight: 600; color: #1c1e21; margin: 0.2rem 0; }
                .result-breadcrumb { font-size: 0.75rem; color: #3578e5; margin-bottom: 0.3rem; }
                .result-summary { font-size: 0.82rem; color: #666; line-height: 1.5; }
                .no-results { color: #888; text-align: center; padding: 3rem; }
              </style>
            </head>
            <body>
            <header>
              <a class="home" href="YADOC_BASE_PATH/">Documentation Portal</a>
            </header>
            <main>
            """.replace("YADOC_BASE_PATH", base.prefix()));
        sb.append(RelatedDocsView.searchWidgetBlock(text, "tfidf", true, scopesParam));

        sb.append("<div class=\"query-box\"><div class=\"query-label\">Query text:</div>")
          .append("<div class=\"query-text\">").append(escHtml(snippet)).append("</div></div>\n");

        sb.append("<p class=\"result-count\"><strong>").append(hits.size())
          .append("</strong> related document(s) found");
        String narrowedTo = scopeLabel(scopesParam);
        if (!narrowedTo.isBlank()) sb.append(" &mdash; ").append(escHtml(narrowedTo));
        sb.append("</p>\n");

        if (hits.isEmpty()) {
            sb.append("<p class=\"no-results\">No related documents found.</p>\n");
        } else {
            for (var hit : hits) {
                String href = hit.get("path");
                String displayProject = "";
                if (href != null && href.startsWith("/")) {
                    int sl = href.indexOf('/', 1);
                    displayProject = sl > 0 ? href.substring(1, sl) : href.substring(1);
                }
                sb.append("<a class=\"result\" href=\"").append(escHtml(href != null ? base.url(href) : "#")).append("\">\n");
                sb.append("  <div class=\"result-project\">").append(escHtml(displayProject)).append("</div>\n");
                sb.append("  <div class=\"result-title\">").append(escHtml(hit.get("title") != null ? hit.get("title") : "")).append("</div>\n");
                sb.append("  <div class=\"result-breadcrumb\">").append(escHtml(pathToBreadcrumb(href))).append("</div>\n");
                sb.append("  <div class=\"result-summary\">").append(escHtml(hit.get("summary") != null ? hit.get("summary") : "")).append("</div>\n");
                sb.append("</a>\n");
            }
        }

        sb.append("</main>\n");
        sb.append(RelatedDocsView.searchWidgetScript(base));
        sb.append("</body>\n</html>\n");
        respond(ex, 200, "text/html; charset=UTF-8", HttpUtils.injectResponsive(sb.toString()));
    }

    private Map<String, String> parseFormBody(String body) {
        Map<String, String> params = new java.util.HashMap<>();
        if (body == null || body.isBlank()) return params;
        for (String pair : body.split("&")) {
            int eq = pair.indexOf('=');
            if (eq < 0) continue;
            try {
                String key = java.net.URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                String val = java.net.URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                params.put(key, val);
            } catch (Exception ignored) {}
        }
        return params;
    }

    // ---- MoreLikeThis across projects ---------------------------

    /**
     * Finds documents similar to {@code bodyText} across all projects whose searcher locale
     * matches {@code locale}, using a {@link MultiReader} for globally normalized scores.
     *
     * @param bodyText    source text to compare against
     * @param locale      target locale ("ja" or "en")
     * @param excludePath page path to exclude from results (empty string to exclude nothing)
     * @return up to 50 result maps with keys: title, path (project-prefixed), summary
     */
    private List<Map<String, String>> moreLikeThisAcrossProjects(String bodyText, String locale,
                                                                  String excludePath) throws Exception {
        return moreLikeThisAcrossProjects(bodyText, locale, excludePath, null);
    }

    /**
     * The same search among the pages {@code filter} selects ({@code null} for every page). The filter is part
     * of the query, so the pages it leaves out do not use up places among the 50 results.
     */
    private List<Map<String, String>> moreLikeThisAcrossProjects(String bodyText, String locale, String excludePath,
                                                                  org.apache.lucene.search.Query filter) throws Exception {
        if (bodyText == null || bodyText.isBlank()) return List.of();

        List<String> keys = new ArrayList<>();
        List<DirectoryReader> readers = new ArrayList<>();
        Map<String, String> searcherLocales = searcherLocales();
        for (var entry : searchers.entrySet()) {
            String key = entry.getKey();
            String keyLocale = searcherLocales.get(key);
            if (keyLocale == null || !keyLocale.equals(locale)) continue;
            ActorRef<LuceneSearcher> sRef = entry.getValue();
            if (!sRef.ask(LuceneSearcher::isAvailable).join()) continue;
            try {
                readers.add(sRef.ask(s -> { try { return s.getReader(); } catch (IOException e) { throw new RuntimeException(e); } }).join());
                keys.add(key);
            } catch (Exception e) {
                System.err.println("Cannot open reader for " + key + ": " + e.getMessage());
            }
        }
        if (readers.isEmpty()) return List.of();

        int[] offsets = new int[readers.size()];
        for (int i = 1; i < readers.size(); i++) {
            offsets[i] = offsets[i - 1] + readers.get(i - 1).maxDoc();
        }

        var mr = new MultiReader(readers.toArray(new DirectoryReader[0]), false);
        var mlt = new MoreLikeThis(mr);
        mlt.setAnalyzer("en".equals(locale) ? new StandardAnalyzer() : new JapaneseAnalyzer());
        mlt.setFieldNames(new String[]{"body", "body_ng"});
        mlt.setMinTermFreq(1);
        mlt.setMinDocFreq(1);
        mlt.setMaxDocFreqPct(100);
        mlt.setMaxQueryTerms(100);

        org.apache.lucene.search.Query query = mlt.like("body", new java.io.StringReader(bodyText));
        if (filter != null) {
            query = new org.apache.lucene.search.BooleanQuery.Builder()
                    .add(query, org.apache.lucene.search.BooleanClause.Occur.MUST)
                    .add(filter, org.apache.lucene.search.BooleanClause.Occur.FILTER)
                    .build();
        }
        var globalSearcher = new IndexSearcher(mr);
        var topDocs = globalSearcher.search(query, (50 + 1) * 3);
        var stored = globalSearcher.storedFields();

        List<Map<String, String>> results = new ArrayList<>();
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (var sd : topDocs.scoreDocs) {
            if (results.size() >= 50) break;
            var doc = stored.document(sd.doc);
            String path = doc.get("path") != null ? doc.get("path") : "";
            if (!excludePath.isEmpty() && excludePath.equals(path)) continue;
            if (!seen.add(path)) continue;

            // Determine which project this document belongs to
            int projIdx = keys.size() - 1;
            for (int i = 0; i < offsets.length - 1; i++) {
                if (sd.doc < offsets[i + 1]) { projIdx = i; break; }
            }
            String key = keys.get(projIdx);
            String projectName = key.contains(":") ? key.substring(0, key.indexOf(':')) : key;

            String body = doc.get("body") != null ? doc.get("body") : "";
            String desc = doc.get("description");
            String snippet = (desc != null && !desc.isBlank()) ? desc
                : (body.length() > 250 ? body.substring(0, 250) + "…" : body);
            // Same key set as globalSearch's hits: a caller that reads one route's results must be
            // able to read another's the same way — in particular "id" and "srcPath", without which
            // a hit cannot be resolved or its source file opened.
            results.add(Map.of(
                "project",  projectName,
                "id",       doc.get("doc_id")   != null ? doc.get("doc_id")   : "",
                "title",    doc.get("title")    != null ? doc.get("title")    : "",
                "pagePath", path,
                "path",     "/" + projectName + path,
                "srcPath",  doc.get("src_path") != null ? doc.get("src_path") : "",
                "summary",  snippet
            ));
        }
        return results;
    }

    /**
     * "More like this" (TF-IDF) across ALL locales. Runs {@link #moreLikeThisAcrossProjects} per
     * locale (each with its own analyzer) and interleaves the results, deduplicated by served path.
     * Used by the paste-text find-related search, which has no language option.
     *
     * @param bodyText    the pasted text
     * @param excludePath a served path to exclude, or "" for none
     * @return merged related-document hit maps across every locale
     * @throws Exception if a per-locale search fails
     */
    private List<Map<String, String>> moreLikeThisAllLocales(String bodyText, String excludePath) throws Exception {
        return moreLikeThisAllLocales(bodyText, excludePath, null);
    }

    /** The same search among the pages {@code filter} selects; {@code null} for every page. */
    private List<Map<String, String>> moreLikeThisAllLocales(String bodyText, String excludePath,
                                                             org.apache.lucene.search.Query filter) throws Exception {
        if (bodyText == null || bodyText.isBlank()) return List.of();
        java.util.LinkedHashSet<String> locales = new java.util.LinkedHashSet<>();
        for (String loc : searcherLocales().values()) if (loc != null) locales.add(loc);
        List<List<Map<String, String>>> perLocale = new ArrayList<>();
        int max = 0;
        for (String loc : locales) {
            List<Map<String, String>> r = moreLikeThisAcrossProjects(bodyText, loc, excludePath, filter);
            if (!r.isEmpty()) { perLocale.add(r); max = Math.max(max, r.size()); }
        }
        return interleaveDedup(perLocale, max);
    }

    // ---- Static file endpoint -----------------------------------

    /**
     * Serves a static file from the project's output directory. Validates against path traversal
     * and returns 404 for missing files. Injects the related-documents widget into HTML pages;
     * it asks /api/related-semantic, which this server answers and the public one does not, which
     * is why the public one stopped injecting it.
     */
    private void handleStatic(HttpExchange ex, Project proj, String rest) throws IOException {
        // Strip the whole run of leading slashes, not just one. Path.resolve returns its argument
        // verbatim when that argument is absolute, so a request path that still begins with "/"
        // after the strip makes the lookup start at the filesystem root instead of the project's.
        Path file = proj.staticDir().resolve(rest.replaceFirst("^/+", "")).normalize();
        if (!file.startsWith(proj.staticDir())) { respond(ex, 403, "text/plain", "Forbidden"); return; }
        if (Files.isDirectory(file)) {
            Path index = file.resolve("index.html").normalize();
            if (!index.startsWith(proj.staticDir()) || !Files.exists(index)) {
                respond(ex, 404, "text/html",
                    "<html><head><meta charset=\"UTF-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\"></head><body><h1>404 Not Found</h1><p>" + escHtml(rest) + "</p></body></html>");
                return;
            }
            // Serve the page only under the "/"-terminated URL. Without the slash the browser
            // resolves the page's relative references one directory too high, so same-directory
            // images, PDFs and sibling links all come back 404.
            if (!rest.endsWith("/")) {
                HttpUtils.redirect(ex, HttpUtils.withTrailingSlash(ex.getRequestURI()));
                return;
            }
            file = index;
        } else if (!Files.exists(file)) {
            respond(ex, 404, "text/html",
                "<html><head><meta charset=\"UTF-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\"></head><body><h1>404 Not Found</h1><p>" + escHtml(rest) + "</p></body></html>");
            return;
        }
        byte[] body = Files.readAllBytes(file);
        String ct = contentType(file.toString());
        ex.getResponseHeaders().set("Content-Type", ct);
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        // SAMEORIGIN / frame-ancestors 'self': the portal embeds each project's pages in its
        // own right-pane iframe (same origin), while still blocking cross-origin framing.
        ex.getResponseHeaders().set("X-Frame-Options", "SAMEORIGIN");
        if (ct.startsWith("text/html")) {
            ex.getResponseHeaders().set("Content-Security-Policy",
                "default-src 'self'; " +
                "script-src 'self' 'unsafe-inline' https://cdn.jsdelivr.net; " +
                "style-src 'self' 'unsafe-inline' https://cdn.jsdelivr.net; " +
                "img-src 'self' data: https://dtn1.ddbj.nig.ac.jp:10443; " +
                "font-src 'self' https://cdn.jsdelivr.net; " +
                "connect-src 'self'; " +
                "frame-ancestors 'self';");
            {
                String html = new String(body, StandardCharsets.UTF_8);
                String docPath = "/" + proj.name() + rest;
                // Make the doc follow the portal theme even if its static HTML was built before the
                // theme mechanism existed (no rebuild needed). Skipped for pages already carrying it.
                html = HttpUtils.injectDocTheme(html);
                html = injectRelatedDocs(html, docPath);
                noteServed(docPath, titleOf(html));
                body = html.getBytes(StandardCharsets.UTF_8);
            }
        }
        ex.sendResponseHeaders(200, body.length);
        try (var out = ex.getResponseBody()) { out.write(body); }
    }

    private String injectRelatedDocs(String html, String docPath) {
        String script = """
            <style>
            #related-docs{display:none;margin:2rem auto;max-width:860px;
              border-left:4px solid #3578e5;border-radius:0 6px 6px 0;
              background:#eef4ff;padding:1rem 1.25rem;font-family:sans-serif;}
            #related-docs .related-header{display:flex;align-items:center;
              gap:.5rem;margin-bottom:.75rem;}
            #related-docs .related-icon{font-size:1.1rem;}
            #related-docs .related-title{font-size:0.8rem;font-weight:700;
              text-transform:uppercase;letter-spacing:.06em;color:#3578e5;}
            #related-docs ul{list-style:none;padding:0;margin:0;display:flex;flex-wrap:wrap;gap:.5rem;}
            #related-docs li a{display:block;padding:.3rem .75rem;border-radius:4px;
              border:1px solid #b3cdf5;background:#fff;color:#1a4fa0;
              text-decoration:none;font-size:.85rem;}
            #related-docs li a:hover{background:#d0e4ff;border-color:#3578e5;}
            </style>
            <div id="related-docs">
              <div class="related-header">
                <span class="related-icon">🔗</span>
                <span class="related-title">Related Documents (autogenerated)</span>
              </div>
              <ul id="related-list"></ul>
            </div>
            <script>
            (function(){
              var path = %s;
              fetch(YADOC_BASE_PATH_JS + '/api/related?path=' + encodeURIComponent(path))
                .then(function(r){return r.json();})
                .then(function(docs){
                  var box = document.getElementById('related-docs');
                  var ul = document.getElementById('related-list');
                  if(!box || !ul || !docs.length) return;
                  docs.slice(0, 10).forEach(function(d){
                    var li = document.createElement('li');
                    var a = document.createElement('a');
                    a.href = YADOC_BASE_PATH_JS + d.path;
                    a.textContent = d.title || d.path;
                    a.title = d.summary || '';
                    li.appendChild(a);
                    ul.appendChild(li);
                  });
                  var footer = document.createElement('div');
                  footer.style.cssText = 'margin-top:.6rem;font-size:.8rem;';
                  var seeAll = document.createElement('a');
                  seeAll.href = YADOC_BASE_PATH_JS + '/related?path=' + encodeURIComponent(path);
                  seeAll.textContent = 'See all ' + docs.length + ' related documents →';
                  seeAll.style.cssText = 'color:#1a4fa0;text-decoration:none;';
                  footer.appendChild(seeAll);
                  box.appendChild(footer);
                  box.style.display = 'block';
                });
            })();
            </script>
            """.formatted(jsonStr(docPath)).replace("YADOC_BASE_PATH_JS", jsonStr(base.prefix()));

        // Second, independent widget: embedding-based (semantic) related documents,
        // shared with single-project mode (SearchServer) via RelatedDocsView.
        String semScript = RelatedDocsView.semanticWidget(base, docPath);
        return RelatedDocsView.injectBeforeBodyEnd(html, script + semScript);
    }

    // ---- Helpers ------------------------------------------------

    /** Converts a page path like {@code /01_intro/setup.html} to a breadcrumb string like {@code intro › setup}. */
    private String pathToBreadcrumb(String path) {
        if (path == null || path.isEmpty()) return "";
        return Arrays.stream(path.replaceFirst("^/", "").split("/"))
            .map(seg -> seg.replaceFirst("^\\d+_", "").replaceAll("\\.html$", ""))
            .filter(s -> !s.isEmpty())
            .collect(java.util.stream.Collectors.joining(" › "));
    }

    private String queryParam(HttpExchange ex, String key) { return HttpUtils.queryParam(ex, key); }
    /**
     * Answers {@code GET /favicon.ico} with the portal's own icon, the same 32x32 PNG the portal
     * page declares inline. One icon for the whole origin: a browser asks the origin root, not the
     * project directory, so a per-project icon would never be requested.
     */
    private void serveFavicon(HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        byte[] png = java.util.Base64.getDecoder().decode(PORTAL_FAVICON_BASE64);
        ex.getResponseHeaders().add("Cache-Control", "public, max-age=86400");
        HttpUtils.respond(ex, 200, "image/png", png);
    }

    private void respond(HttpExchange ex, int code, String ct, String body) throws IOException { HttpUtils.respond(ex, code, ct, body); }
    private String contentType(String path) { return HttpUtils.contentType(path); }

    /**
     * Reads the Docusaurus configuration file and extracts left-positioned navbar labels, or takes
     * them from the navigation tree if the project is configured by {@code html-saurus.yaml}.
     * These labels are displayed on the portal index page to describe each project's content.
     *
     * @param projectDir root directory of the project
     * @return list of navbar label strings, or an empty list if the config is missing or unreadable
     */
    private List<String> readNavbarLabels(Path projectDir) {
        Path config = Projects.docusaurusConfig(projectDir);
        try {
            if (config == null) return NavTreeBuilder.navbarLabels(projectDir);
            List<String> lines = Files.readAllLines(config, StandardCharsets.UTF_8);
            List<String> labels = new ArrayList<>();
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i).trim();
                if (line.startsWith("//")) continue;
                if (line.contains("position: 'left'") || line.contains("position: \"left\"")) {
                    // Inline form: {to: '/blog', label: 'Blog', position: 'left'}
                    if (line.contains("label:")) {
                        String label = line.replaceFirst(".*label:\\s*['\"]", "").replaceFirst("['\"],?.*$", "");
                        if (!label.isBlank()) labels.add(label);
                        continue;
                    }
                    // Multi-line form: look forward only to avoid picking up previous item's label
                    int end = Math.min(lines.size() - 1, i + 3);
                    for (int j = i + 1; j <= end; j++) {
                        String ll = lines.get(j).trim();
                        if (ll.startsWith("label:")) {
                            String label = ll.replaceFirst("^label:\\s*['\"]", "").replaceFirst("['\"],?\\s*$", "");
                            if (!label.isBlank()) labels.add(label);
                            break;
                        }
                    }
                }
            }
            return labels;
        } catch (IOException e) {
            return List.of();
        }
    }

    private static String escHtml(String s) { return HttpUtils.escapeHtml(s); }
    private String jsonStr(String s) { return HttpUtils.jsonStr(s); }
}
