package com.scivicslab.htmlsaurus;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;

/**
 * The three stages that turn a project's Markdown into something a reader can use: the static
 * HTML, the Lucene full-text index, and the embedding vectors.
 *
 * <p>Each reads the Markdown and nothing another stage wrote, so they may run in any order and at
 * the same time. build-only mode runs whichever
 * of them it was asked for and stops; production mode and portal mode run them and then serve
 * what came out. That is why the stages live in the library and not in a mode.
 */
public final class BuildStages {

    private BuildStages() {}

    /**
     * Set by {@code --no-diagrams}. The figures next to the Markdown are normally rebuilt as part
     * of the HTML stage; this turns that off for a run that only needs the pages.
     */
    private static boolean skipDiagrams = false;

    /** Stops the HTML stage from regenerating the figures beside the Markdown. */
    public static void skipDiagrams(boolean skip) {
        skipDiagrams = skip;
    }

    /** Set by {@code --strict-links} and {@code --ignore-links}; see {@link LinkPolicy}. */
    private static LinkPolicy linkPolicy = LinkPolicy.WARN;

    /** Chooses what the HTML stage does about broken same-site links in the pages it wrote. */
    public static void linkPolicy(LinkPolicy policy) {
        linkPolicy = policy;
    }

    /** Number of semantic neighbours kept per document. */
    public static final int SEMANTIC_TOP_K = 20;

    /**
     * Ensures each project's embedding vector cache ({@code search-embedding/vectors.bin})
     * is present and made from the Markdown as it is now, (re)building stale ones via
     * the shared embedding server. The model is NOT run in-process: each document's text is
     * sent over HTTP, to {@code quarkus-gpu-broker} when {@code GPU_BROKER_URL} is set and to
     * {@link EmbeddingClient#DEFAULT_BASE_URL} otherwise ({@link EmbeddingClient#defaultBaseUrl}).
     * {@code EMBEDDING_SERVER_URL} overrides both.
     *
     * <p>If the embedding server is unreachable, this logs a warning and returns: stale or
     * missing projects keep whatever cached vectors they already have (possibly none), so the
     * semantic widget shows fewer/no results, while the independent TF-IDF related-docs and
     * the portal itself are unaffected.
     *
     * @param projects Docusaurus project directories whose documents are embedded
     */
    public static void ensureSemanticVectors(List<Path> projects) {
        ensureSemanticVectors(projects, (number, project, done, total) -> { });
    }

    /** Told where {@link #ensureSemanticVectors(List, VectorProgress)} is. */
    public interface VectorProgress {
        /**
         * @param number  which project of the list, counting from 1
         * @param project the project's directory
         * @param done    how many of its documents have been handled
         * @param total   how many documents it has, or 0 while it is not known that any need embedding
         */
        void at(int number, Path project, int done, int total);
    }

    /** {@link #ensureSemanticVectors(List)}, reporting each project and each document to {@code progress}. */
    public static void ensureSemanticVectors(List<Path> projects, VectorProgress progress) {
        String url = System.getenv("EMBEDDING_SERVER_URL");
        EmbeddingClient embed = new EmbeddingClient(url);
        if (!embed.isReachable()) {
            System.err.println("WARNING: embedding server not reachable at " + embed.baseUrl()
                    + " — semantic vectors not (re)built this run; using any cached vectors. "
                    + "(TF-IDF related-docs unaffected.) Set EMBEDDING_SERVER_URL to override.");
            return;
        }
        System.out.println("Ensuring semantic vectors via " + embed.baseUrl() + " ...");
        SemanticIndexer.ensureVectors(projects, embed, progress);
    }

    /** Builds with {@link SiteBuilder}'s own default page-conversion parallelism. */
    public static boolean build(Path docsDir, Path outDir, boolean production) {
        return build(docsDir, outDir, production, 0);
    }

    /**
     * Builds static HTML from Markdown files in the docs directory.
     *
     * @param docsDir    source directory containing Markdown files
     * @param outDir     target directory for generated HTML files
     * @param production whether to build in production mode
     * @param threads    page-conversion parallelism (see {@link SiteBuilder#threads}); {@code <= 0}
     *                   keeps {@link SiteBuilder}'s own default
     * <p>The site is written beside {@code outDir} (as {@code <outDir>.building}) and put in place
     * when it is complete, so the pages already there are served for as long as the build takes and
     * a failed build leaves them alone. Builds of one {@code outDir} run one after the other.
     *
     * @return {@code false} when the build failed: the pages could not be written, or the
     *         link policy is {@link LinkPolicy#FAIL} and a page holds a broken link
     */
    public static boolean build(Path docsDir, Path outDir, boolean production, int threads) {
        return buildSerially(outDir, into -> buildInto(docsDir, into, production, threads));
    }

    /**
     * Brings a development site up to date by writing only the pages whose documents changed since the
     * last build ({@link SiteBuilder#update}), into {@code outDir} itself. Builds every page, as
     * {@link #build} does, when that is not enough: there was no such build, or something that every
     * page shows has changed. The link check covers the pages written.
     *
     * @return {@code false} when the build failed
     */
    public static boolean buildChanged(Path docsDir, Path outDir, int threads) {
        // Refusing a site with a broken link means checking the whole of it before it is put in place.
        if (linkPolicy == LinkPolicy.FAIL) return build(docsDir, outDir, false, threads);
        Path target = outDir.toAbsolutePath().normalize();
        return inTurn(target, () -> {
            Boolean updated = updateInPlace(docsDir, target, threads);
            return updated != null ? updated
                    : buildAndSwap(target, into -> buildInto(docsDir, into, false, threads));
        });
    }

    /** Whether the update succeeded, or {@code null} when every page has to be built. */
    private static Boolean updateInPlace(Path docsDir, Path outDir, int threads) {
        if (BuildRecord.load(outDir) == null) return null;
        try {
            regenerateSources(docsDir);
            List<LocaleSite> sites = localeSites(docsDir, outDir);
            Set<String> written = new HashSet<>();
            for (LocaleSite site : sites) {
                Set<String> pages = site.builder(false, threads).update();
                // The locales already updated are built again with the rest.
                if (pages == null) return null;
                String under = outDir.relativize(site.outDir()).toString().replace('\\', '/');
                for (String page : pages) written.add(under.isEmpty() ? page : under + "/" + page);
            }
            System.out.println("  build done : " + docsDir + " (" + written.size() + " changed page(s))");
            if (linkPolicy == LinkPolicy.WARN && !written.isEmpty()) {
                reportBrokenLinks(outDir, docsDir.getParent(), 20, written);
            }
            return true;
        } catch (IOException e) {
            System.err.println("Build failed: " + e.getMessage());
            return false;
        }
    }

    /** Writes a whole site into the directory it is given; {@code false} when the site could not be written. */
    @FunctionalInterface
    interface SiteWriter {
        boolean writeInto(Path dir) throws IOException;
    }

    /** The turn-taking and the swap, with the writing of the site left to {@code writer}. */
    static boolean buildSerially(Path outDir, SiteWriter writer) {
        Path target = outDir.toAbsolutePath().normalize();
        return inTurn(target, () -> buildAndSwap(target, writer));
    }

    /** One build of a site at a time: a second request waits for its turn instead of walking over the files the first is writing. */
    private static boolean inTurn(Path target, ProjectBuildGate.Work<Boolean> build) {
        return inTurn("html", target, build);
    }

    /** One writer of {@code target} at a time, in this process (an actor's queue) and among all of them ({@link SiteLock}). */
    static <R> R inTurn(String what, Path target, ProjectBuildGate.Work<R> work) {
        ProjectBuildGate.Turn turn = new ProjectBuildGate.Turn(BuildGates.gate(), what + ":" + target);
        try {
            return turn.run(() -> SiteLock.holding(what, target, work));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Build of " + target + " failed", e);
        }
    }

    /** The file that keeps a half-built or retired site out of {@code git add}; it holds {@code *}. */
    static final String IGNORE_FILE = ".gitignore";

    /** Makes {@code dir} ignore everything in it, itself included, whatever the repository around it says. */
    private static void ignoreInGit(Path dir) throws IOException {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(IGNORE_FILE), "*\n");
    }

    /** Name of the directory a site is written into while it is built, beside the site's own. */
    static Path stagingDir(Path outDir) {
        return outDir.resolveSibling(outDir.getFileName() + ".building");
    }

    /** Name the old site is moved to for the instant it is replaced. */
    private static Path retiredDir(Path outDir) {
        return outDir.resolveSibling(outDir.getFileName() + ".old");
    }

    /**
     * Writes the whole site, every locale, into {@link #stagingDir}, checks its links there, and only
     * when that succeeded puts it in place of {@code outDir}. Until then {@code outDir} is untouched,
     * so a reader keeps getting the old pages for as long as the build takes, and a build that fails
     * leaves the old site standing. Only the two renames at the end are visible to a reader.
     */
    private static boolean buildAndSwap(Path outDir, SiteWriter writer) {
        Path staging = stagingDir(outDir);
        Path retired = retiredDir(outDir);
        try {
            // A swap that was killed between its two renames: the old site is the only one there is.
            if (!Files.exists(outDir) && Files.exists(retired)) {
                Files.deleteIfExists(retired.resolve(IGNORE_FILE));
                Files.move(retired, outDir);
            }
            deleteTree(staging);   // what a build that was killed left behind
            deleteTree(retired);   // what a swap that was killed left behind
        } catch (IOException e) {
            System.err.println("Build failed: cannot clear " + staging + ": " + e.getMessage());
            return false;
        }
        boolean built = false;
        try {
            // The repository around the site ignores static-html/ by that name only; this directory
            // has another, so it says so itself until it is put in place.
            ignoreInGit(staging);
            built = writer.writeInto(staging);
            if (!built) return false;
            Files.deleteIfExists(staging.resolve(IGNORE_FILE));
            swap(staging, outDir, retired);
            return true;
        } catch (IOException e) {
            System.err.println("Build failed: " + e.getMessage());
            return false;
        } finally {
            try {
                deleteTree(staging);   // gone after a swap; a failed build's pages are not kept
            } catch (IOException e) {
                System.err.println("WARNING: cannot remove " + staging + ": " + e.getMessage());
            }
        }
    }

    /** Puts {@code staging} in place of {@code outDir}, then removes the old site. */
    private static void swap(Path staging, Path outDir, Path retired) throws IOException {
        boolean hadOld = Files.exists(outDir);
        if (hadOld) {
            Files.move(outDir, retired);
            ignoreInGit(retired);   // it is deleted next, which takes a while for a large site
        }
        try {
            Files.move(staging, outDir);
        } catch (IOException e) {
            if (hadOld) Files.move(retired, outDir);   // put the old site back
            throw e;
        }
        if (hadOld) {
            try {
                deleteTree(retired);
            } catch (IOException e) {
                System.err.println("WARNING: new site is in place, but " + retired + " could not be removed: " + e.getMessage());
            }
        }
    }

    /** Deletes a directory tree if it exists. */
    static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        Files.walkFileTree(dir, new java.nio.file.SimpleFileVisitor<>() {
            @Override
            public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return java.nio.file.FileVisitResult.CONTINUE;
            }
            @Override
            public java.nio.file.FileVisitResult postVisitDirectory(Path d, IOException exc) throws IOException {
                Files.delete(d);
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
    }

    /** The actor that gives out the turns; made when the first build asks for it. Builds of different sites run on its pool side by side. */
    private static final class BuildGates {
        private static final ActorSystem SYSTEM = new ActorSystem("html-build-gate", Math.max(4, Runtime.getRuntime().availableProcessors()));
        private static final ActorRef<ProjectBuildGate> GATE = ProjectBuildGate.host(SYSTEM);
        static ActorRef<ProjectBuildGate> gate() { return GATE; }
    }

    /**
     * Regenerates the Markdown that rule files generate. Every stage reads it, so it is done before
     * stages are run at the same time; the HTML stage by itself does it for its own project.
     */
    public static void regenerateMarkdown(Path docsDir) {
        if (!skipDiagrams) RuleFileBuilder.rebuild(docsDir);
    }

    /** Regenerates the files beside the Markdown that the pages are built from. */
    private static void regenerateSources(Path docsDir) {
        if (skipDiagrams) return;
        // Figures first: the .png a page embeds is regenerated from its .jsh when out of date,
        // so a document and its diagrams are never out of step (DiagramBuilder).
        DiagramBuilder.rebuild(docsDir);
        // The .md a page is built from is regenerated from its .lisp when out of date, for the
        // same reason (RuleFileBuilder).
        RuleFileBuilder.rebuild(docsDir);
    }

    /** One locale of a site: its documents, its directory, and the locales it links to. */
    private record LocaleSite(Path docsDir, Path outDir, String locale, String defaultLocale, List<String> locales) {
        SiteBuilder builder(boolean production, int threads) {
            SiteBuilder builder = new SiteBuilder(docsDir, outDir, production, locale, defaultLocale, locales);
            return threads > 0 ? builder.threads(threads) : builder;
        }
    }

    /** The locales that have documents, the default one first. */
    private static List<LocaleSite> localeSites(Path docsDir, Path outDir) {
        Path projectDir = docsDir.getParent();
        String[] i18n = Projects.readI18nConfig(projectDir);
        String defaultLocale = i18n.length > 0 ? i18n[0] : null;
        List<String> locales = new ArrayList<>();
        if (defaultLocale != null) locales.add(defaultLocale);
        for (int i = 1; i < i18n.length; i++) {
            if (Projects.hasMarkdownFiles(localeDocs(projectDir, i18n[i]))) locales.add(i18n[i]);
        }
        List<LocaleSite> sites = new ArrayList<>();
        sites.add(new LocaleSite(docsDir, outDir, defaultLocale, defaultLocale, List.copyOf(locales)));
        for (int i = 1; i < locales.size(); i++) {
            String locale = locales.get(i);
            sites.add(new LocaleSite(localeDocs(projectDir, locale), outDir.resolve(locale), locale, defaultLocale,
                    List.copyOf(locales)));
        }
        return sites;
    }

    private static Path localeDocs(Path projectDir, String locale) {
        return projectDir.resolve("i18n/" + locale + "/docusaurus-plugin-content-docs/current");
    }

    private static boolean buildInto(Path docsDir, Path outDir, boolean production, int threads) {
        try {
            regenerateSources(docsDir);
            Path projectDir = docsDir.getParent();
            for (LocaleSite site : localeSites(docsDir, outDir)) {
                site.builder(production, threads).build();
                System.out.println("  build done : " + site.docsDir());
            }
            if (linkPolicy == LinkPolicy.IGNORE) return true;
            boolean strict = linkPolicy == LinkPolicy.FAIL;
            int broken = reportBrokenLinks(outDir, projectDir, strict ? 0 : 20);
            if (strict && broken != 0) {
                System.err.println("Build failed: " + (broken < 0 ? "the link check could not run"
                        : broken + " broken internal link(s), and --" + LinkPolicy.FAIL_OPTION + " is set"));
                return false;
            }
            return true;
        } catch (IOException e) {
            System.err.println("Build failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Prints the same-site references in a built site that resolve to nothing, and returns how many
     * there are. The build only warns: a site that already carries broken links must still build,
     * and {@code links --strict} is what turns the count into a failing exit status.
     *
     * @param outDir      the directory the build wrote
     * @param projectRoot the repository being built, which locates the {@code doc_*} repositories
     *                    that the document ids are checked against
     * @param limit       how many findings to print; {@code <= 0} prints all of them
     * @return the number of broken references found, or {@code -1} when the site could not be read
     */
    public static int reportBrokenLinks(Path outDir, Path projectRoot, int limit) {
        return reportBrokenLinks(outDir, projectRoot, limit, null);
    }

    /** As the public method, for the pages in {@code only}, or for all of them when it is null. */
    private static int reportBrokenLinks(Path outDir, Path projectRoot, int limit, Set<String> only) {
        List<LinkChecker.Finding> findings;
        try {
            findings = LinkChecker.checkInternal(outDir, projectRoot, only);
        } catch (IOException e) {
            System.err.println("Link check failed: " + e.getMessage());
            return -1;
        }
        if (findings.isEmpty()) {
            System.out.println("  links ok   : " + outDir);
            return 0;
        }
        System.err.println("WARNING: " + findings.size() + " broken internal link(s) in " + outDir);
        int shown = limit > 0 ? Math.min(limit, findings.size()) : findings.size();
        for (LinkChecker.Finding f : findings.subList(0, shown)) {
            System.err.println("  " + f.kind() + "  " + f.page() + "  ->  " + f.href());
        }
        if (shown < findings.size()) {
            System.err.println("  ... " + (findings.size() - shown) + " more; run the links command to list all.");
        }
        return findings.size();
    }

    /**
     * Rebuilds search indexes for all locales of a project.
     * Indexes the default locale into {@code search-index/} and each alternate locale
     * (when it has Markdown content) into {@code search-index/<locale>/}.
     *
     * @param projectDir root directory of the project
     * @param production whether to use production-mode clean URLs in the index
     */
    public static void reindexAll(Path projectDir, boolean production) {
        indexLocales(projectDir, production, false);
    }

    /**
     * As {@link #reindexAll} for a development site, but leaving out the locales whose documents have
     * not changed since they were indexed.
     *
     * @return how many indexes were rebuilt
     */
    public static int reindexChanged(Path projectDir) {
        return indexLocales(projectDir, false, true);
    }

    private static int indexLocales(Path projectDir, boolean production, boolean onlyChanged) {
        int written = 0;
        for (SearchIndexer indexer : indexers(projectDir, production)) {
            if (index(indexer, onlyChanged)) written++;
        }
        return written;
    }

    /** One indexer for each locale of a project that has documents, the default one first. */
    static List<SearchIndexer> indexers(Path projectDir, boolean production) {
        List<SearchIndexer> indexers = new ArrayList<>();
        String[] i18n = Projects.readI18nConfig(projectDir);
        String defaultLocale = i18n.length > 0 ? i18n[0] : null;
        Path baseIndexDir = projectDir.resolve("search-index");

        // Index default locale, with the blog posts that sit beside its docs
        indexers.add(new SearchIndexer(projectDir.resolve("docs"), baseIndexDir, defaultLocale, defaultLocale, production,
                projectDir.resolve("blog")));

        // Index alternate locales
        for (int i = 1; i < i18n.length; i++) {
            String locale = i18n[i];
            Path localeDocs = localeDocs(projectDir, locale);
            if (Projects.hasMarkdownFiles(localeDocs)) {
                indexers.add(new SearchIndexer(localeDocs, baseIndexDir.resolve(locale), locale, defaultLocale, production,
                        projectDir.resolve("i18n/" + locale + "/docusaurus-plugin-content-blog")));
            }
        }
        return indexers;
    }

    /**
     * Builds a Lucene full-text search index from Markdown files.
     *
     * @param docsDir  source directory containing Markdown files
     * @param indexDir target directory for the Lucene index
     */
    public static void reindex(Path docsDir, Path indexDir) {
        reindex(docsDir, indexDir, null, false);
    }

    /**
     * Builds a Lucene full-text search index from Markdown files for a specific locale.
     *
     * @param docsDir    source directory containing Markdown files
     * @param indexDir   target directory for the Lucene index
     * @param locale     locale code (e.g. {@code "ja"}, {@code "en"}), or {@code null} for Japanese default
     * @param production whether to use production-mode clean URLs
     */
    public static void reindex(Path docsDir, Path indexDir, String locale, boolean production) {
        reindex(docsDir, indexDir, locale, production, null);
    }

    /**
     * Builds the index for one locale from its docs and its blog posts.
     *
     * @param blogDir the locale's blog directory, or {@code null} when the project has no blog
     */
    public static void reindex(Path docsDir, Path indexDir, String locale, boolean production, Path blogDir) {
        reindex(docsDir, indexDir, locale, "ja", production, blogDir);
    }

    /**
     * Builds the index for one locale, told which locale the site writes at the root.
     *
     * @param defaultLocale the project's default locale, whose pages carry no locale segment
     */
    public static void reindex(Path docsDir, Path indexDir, String locale, String defaultLocale,
                        boolean production, Path blogDir) {
        index(new SearchIndexer(docsDir, indexDir, locale, defaultLocale, production, blogDir), false);
    }

    /** Writes one index, unless {@code onlyChanged} and it is up to date; whether it was written. */
    private static boolean index(SearchIndexer indexer, boolean onlyChanged) {
        Path target = indexer.indexDir().toAbsolutePath().normalize();
        return inTurn("index", target, () -> {
            try {
                Files.createDirectories(target);
                if (onlyChanged && indexer.isUpToDate()) return false;
                indexer.index();
                System.out.println("  index done : " + indexer.indexDir());
                return true;
            } catch (IOException e) {
                System.err.println("Index failed: " + e.getMessage());
                return false;
            }
        });
    }
}
